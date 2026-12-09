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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
                .priority(1)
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
    void exhaustedFailureShouldDropHighPriorityAndScheduleAutoRetryForLowAndEmail() {
        insertAccepted("MSG_IDEM_5", "BIZ_IDEM_5");

        // 高优短信重试耗尽：直接丢弃，manual_review=0 且不排自动重投
        dispatchExecutor.markFailed(task("MSG_IDEM_5"), "VENDOR_A返回异常状态: 500",
                ErrorCode.VENDOR_REJECTED.getCode());

        MsgRecord highRecord = msgRecordMapper.selectByMessageId("MSG_IDEM_5");
        assertEquals(MsgStatus.FAILED, highRecord.getStatus());
        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), highRecord.getErrorCode());
        assertEquals(0, highRecord.getManualReview());
        assertNull(highRecord.getNextRetryTime());

        // 低优短信重试耗尽：写入阶梯 next_retry_time 进入后台全自动重投，manual_review=0
        insertAccepted("MSG_IDEM_LOW_RETRY", "BIZ_IDEM_LOW_RETRY");
        MessageDispatchTask lowTask = MessageDispatchTask.builder()
                .messageId("MSG_IDEM_LOW_RETRY")
                .channelType("SMS")
                .priority(2)
                .receiver("13800138000")
                .renderedContent("活动通知")
                .build();
        dispatchExecutor.markFailed(lowTask, "VENDOR_A返回异常状态: 500",
                ErrorCode.VENDOR_REJECTED.getCode());

        MsgRecord lowRecord = msgRecordMapper.selectByMessageId("MSG_IDEM_LOW_RETRY");
        assertEquals(MsgStatus.FAILED, lowRecord.getStatus());
        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), lowRecord.getErrorCode());
        assertEquals(0, lowRecord.getManualReview());
        assertNotNull(lowRecord.getNextRetryTime(), "低优短信重试耗尽应自动排入阶梯重投时间");

        // 邮件重试耗尽：同样自动排入阶梯重投
        insertAccepted("MSG_IDEM_EMAIL_RETRY", "BIZ_IDEM_EMAIL_RETRY");
        MessageDispatchTask emailTask = MessageDispatchTask.builder()
                .messageId("MSG_IDEM_EMAIL_RETRY")
                .channelType("EMAIL")
                .priority(1)
                .receiver("alice@example.com")
                .renderedContent("账单提醒")
                .build();
        dispatchExecutor.markFailed(emailTask, "SMTP连接失败",
                ErrorCode.VENDOR_UNREACHABLE.getCode());

        MsgRecord emailRecord = msgRecordMapper.selectByMessageId("MSG_IDEM_EMAIL_RETRY");
        assertEquals(MsgStatus.FAILED, emailRecord.getStatus());
        assertEquals(0, emailRecord.getManualReview());
        assertNotNull(emailRecord.getNextRetryTime(), "邮件重试耗尽应自动排入阶梯重投时间");
    }

    @Test
    void missingRecordShouldNotBeClaimable() {
        assertFalse(dispatchExecutor.sendAndUpdate(task("MSG_NOT_EXIST")));
        assertEquals(0, vendorCalls.get());
    }

    @Test
    void expiredOtpTaskShouldTransitionToFailedExpiredWithoutCallingVendor() {
        insertAccepted("MSG_IDEM_EXPIRED", "BIZ_IDEM_EXPIRED");
        MessageDispatchTask expired = task("MSG_IDEM_EXPIRED");
        expired.setExpireAtMillis(System.currentTimeMillis() - 10_000L);

        assertFalse(dispatchExecutor.sendAndUpdate(expired));
        assertEquals(0, vendorCalls.get(), "过期验证码绝不得调用供应商外发");

        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_IDEM_EXPIRED");
        assertEquals(MsgStatus.FAILED, record.getStatus());
        assertEquals(ErrorCode.MESSAGE_EXPIRED.getCode(), record.getErrorCode());
        assertEquals(0, record.getManualReview());
    }

    @Test
    void lastRetryFailureShouldTransitionDirectlyFrom15To40WithoutRevertingTo10() {
        insertAccepted("MSG_IDEM_LAST", "BIZ_IDEM_LAST");
        ChannelSender failing = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(failing);
        when(failing.send(any())).thenThrow(new BizException(ErrorCode.VENDOR_REJECTED, "HTTP 500"));

        ConsumerSendBridge bridge = new ConsumerSendBridge(dispatchExecutor);
        // reconsumeTimes=2 == lastReconsumeTime=2，高优短信末次重试直接 15 → 40 丢弃（manual_review=0）
        bridge.dispatch(task("MSG_IDEM_LAST"), 2, 2, "高优短信");

        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_IDEM_LAST");
        assertEquals(MsgStatus.FAILED, record.getStatus());
        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), record.getErrorCode());
        assertEquals(0, record.getManualReview());
        assertNull(record.getNextRetryTime());
    }

    @Test
    void emailChannelWithoutCallbackShouldDirectlyLandOnDelivered30() {
        insertAccepted("MSG_IDEM_EMAIL", "BIZ_IDEM_EMAIL");
        ChannelSender emailSender = mock(ChannelSender.class);
        when(channelRouter.route("EMAIL")).thenReturn(emailSender);
        when(emailSender.send(any())).thenReturn(ChannelSendResult.delivered("EMAIL_MOCK", "EM_001"));

        MessageDispatchTask emailTask = MessageDispatchTask.builder()
                .messageId("MSG_IDEM_EMAIL")
                .channelType("EMAIL")
                .receiver("alice@example.com")
                .renderedContent("欢迎注册")
                .build();

        assertTrue(dispatchExecutor.sendAndUpdate(emailTask));

        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_IDEM_EMAIL");
        assertEquals(MsgStatus.DELIVERED, record.getStatus(), "无异步回执的邮件渠道成功后应直接落 30 已送达");
        assertEquals("EMAIL_MOCK", record.getVendorCode());
        assertEquals("EM_001", record.getVendorMsgId());
    }
}
