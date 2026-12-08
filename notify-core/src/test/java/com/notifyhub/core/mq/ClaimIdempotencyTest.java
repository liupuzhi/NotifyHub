package com.notifyhub.core.mq;

import com.notifyhub.core.channel.ChannelRouter;
import com.notifyhub.core.channel.ChannelSendResult;
import com.notifyhub.core.channel.ChannelSender;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 幂等性验收：在真实数据库上验证「状态抢占」的原子性。
 *
 * <p>mock 无法体现 {@code UPDATE ... WHERE status = 10} 的行锁语义，
 * 因此这里直接连库，用并发线程验证只有一个执行者能抢到发送权。</p>
 *
 * <p>注意：本类<b>不使用</b> {@code @Transactional}。测试事务在未提交前对其它线程不可见，
 * 而并发抢占必须在不同连接上竞争同一行才有意义。改为每个用例自行清理数据。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
class ClaimIdempotencyTest {

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    private ChannelRouter channelRouter;
    private MessageDispatchExecutor dispatchExecutor;

    private final AtomicInteger vendorCalls = new AtomicInteger();

    @BeforeEach
    void setUp() {
        cleanup();
        vendorCalls.set(0);
        channelRouter = mock(ChannelRouter.class);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenAnswer(invocation -> {
            vendorCalls.incrementAndGet();
            return ChannelSendResult.of("VENDOR_A", "VA_" + vendorCalls.get());
        });
        dispatchExecutor = new MessageDispatchExecutor(channelRouter, msgRecordMapper);
    }

    @AfterEach
    void tearDown() {
        cleanup();
    }

    /** 清理本类产生的测试数据，避免污染其它用例与真实环境。 */
    private void cleanup() {
        List<MsgRecord> rows = msgRecordMapper.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<MsgRecord>lambdaQuery()
                        .likeRight(MsgRecord::getMessageId, "MSG_IDEM_"));
        for (MsgRecord row : rows) {
            msgRecordMapper.deleteById(row.getId());
        }
    }

    private MessageDispatchTask task(String messageId) {
        return MessageDispatchTask.builder()
                .messageId(messageId)
                .channelType("SMS")
                .receiver("13800138000")
                .renderedContent("验证码 123456")
                .build();
    }

    private void insertAccepted(String messageId, String bizId) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .receiver("13800138000")
                .renderedContent("验证码 123456")
                .status(MsgStatus.ACCEPTED)
                .build());
    }

    @Test
    void secondDeliveryShouldBeSkippedWhenStatusAlreadyAdvanced() {
        insertAccepted("MSG_IDEM_1", "BIZ_IDEM_1");

        // 第一次：抢占成功并外发
        assertTrue(dispatchExecutor.sendAndUpdate(task("MSG_IDEM_1")));
        assertEquals(1, vendorCalls.get());
        assertEquals(MsgStatus.VENDOR_ACCEPTED,
                msgRecordMapper.selectByMessageId("MSG_IDEM_1").getStatus());

        // 第二次：模拟 MQ 重复投递，状态已是 20，抢不到
        assertFalse(dispatchExecutor.sendAndUpdate(task("MSG_IDEM_1")));
        assertEquals(1, vendorCalls.get(), "重复投递不得再次调用供应商");
    }

    @Test
    void shouldOnlyAllowOneWinnerAmongConcurrentClaims() throws Exception {
        insertAccepted("MSG_IDEM_2", "BIZ_IDEM_2");

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger winners = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    if (dispatchExecutor.sendAndUpdate(task("MSG_IDEM_2"))) {
                        winners.incrementAndGet();
                    }
                } catch (Exception ignored) {
                    // 并发下可能出现瞬时冲突，不影响「只有一个赢家」的断言
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(20, TimeUnit.SECONDS), "并发任务未在预期时间内完成");
        pool.shutdownNow();

        assertEquals(1, winners.get(), "并发抢占只允许一个成功");
        assertEquals(1, vendorCalls.get(), "供应商只应被调用一次");
    }

    @Test
    void retryableFailureShouldReleaseClaimSoRedeliveryCanResend() {
        insertAccepted("MSG_IDEM_3", "BIZ_IDEM_3");

        ChannelSender failing = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(failing);
        when(failing.send(any())).thenThrow(new BizException(ErrorCode.VENDOR_REJECTED, "HTTP 500"));

        assertThrows(BizException.class, () -> dispatchExecutor.sendAndUpdate(task("MSG_IDEM_3")));

        // 可重试失败后状态回退到 10，重投才能再次抢占
        assertEquals(MsgStatus.ACCEPTED,
                msgRecordMapper.selectByMessageId("MSG_IDEM_3").getStatus());

        ChannelSender ok = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(ok);
        when(ok.send(any())).thenReturn(ChannelSendResult.of("VENDOR_A", "VA_RETRY"));

        assertTrue(dispatchExecutor.sendAndUpdate(task("MSG_IDEM_3")),
                "回退后重投应能重新抢到发送权");
        assertEquals(MsgStatus.VENDOR_ACCEPTED,
                msgRecordMapper.selectByMessageId("MSG_IDEM_3").getStatus());
    }

    @Test
    void timeoutShouldNotReleaseClaim() {
        insertAccepted("MSG_IDEM_4", "BIZ_IDEM_4");

        ChannelSender failing = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(failing);
        when(failing.send(any())).thenThrow(new BizException(ErrorCode.VENDOR_TIMEOUT, "read timeout"));

        assertThrows(BizException.class, () -> dispatchExecutor.sendAndUpdate(task("MSG_IDEM_4")));

        // 超时结果未知，状态停留在 15，不释放抢占，避免重投重复发送
        assertEquals(MsgStatus.SENDING,
                msgRecordMapper.selectByMessageId("MSG_IDEM_4").getStatus());
    }

    @Test
    void exhaustedFailureShouldPersistErrorCodeAndFlagManualReview() {
        insertAccepted("MSG_IDEM_5", "BIZ_IDEM_5");

        dispatchExecutor.markFailed("MSG_IDEM_5", "VENDOR_A返回异常状态: 500",
                ErrorCode.VENDOR_REJECTED.getCode());

        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_IDEM_5");
        assertEquals(MsgStatus.FAILED, record.getStatus());
        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), record.getErrorCode());
        assertEquals(1, record.getManualReview());
    }

    @Test
    void missingRecordShouldNotBeClaimable() {
        assertFalse(dispatchExecutor.sendAndUpdate(task("MSG_NOT_EXIST")));
        assertEquals(0, vendorCalls.get());
    }
}
