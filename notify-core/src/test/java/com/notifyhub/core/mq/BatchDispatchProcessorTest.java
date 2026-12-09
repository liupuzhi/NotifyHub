package com.notifyhub.core.mq;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.batch.TaskCancelChecker;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 群发批消息消费端集成测试（直连真实 MySQL 验证 INSERT IGNORE、状态抢占去重与撤回落库）。
 */
@SpringBootTest
@ActiveProfiles("test")
class BatchDispatchProcessorTest {

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    private TaskCancelChecker taskCancelChecker;
    private ChannelRouter channelRouter;
    private ChannelSender smsSender;
    private BatchDispatchProcessor processor;

    @BeforeEach
    void setUp() {
        cleanup();
        taskCancelChecker = mock(TaskCancelChecker.class);
        channelRouter = mock(ChannelRouter.class);
        smsSender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(smsSender);
        when(taskCancelChecker.isCancelled(any())).thenReturn(false);

        MessageDispatchExecutor dispatchExecutor = new MessageDispatchExecutor(channelRouter, msgRecordMapper);
        ConsumerSendBridge sendBridge = new ConsumerSendBridge(dispatchExecutor);
        processor = new BatchDispatchProcessor(taskCancelChecker, msgRecordMapper, sendBridge);
    }

    @AfterEach
    void tearDown() {
        cleanup();
    }

    private void cleanup() {
        msgRecordMapper.delete(Wrappers.<MsgRecord>lambdaQuery()
                .likeRight(MsgRecord::getMessageId, "MSG_BATCH_TEST_"));
    }

    private BatchDispatchMessage sampleBatch(String taskId, String suffix) {
        return BatchDispatchMessage.builder()
                .taskId(taskId)
                .batchNo(1)
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(2)
                .items(List.of(
                        BatchDispatchItem.builder()
                                .messageId("MSG_BATCH_TEST_" + suffix + "_1")
                                .bizId("BIZ_BATCH_TEST_" + suffix + "_1")
                                .receiver("13800138001")
                                .renderedContent("群发内容1")
                                .build(),
                        BatchDispatchItem.builder()
                                .messageId("MSG_BATCH_TEST_" + suffix + "_2")
                                .bizId("BIZ_BATCH_TEST_" + suffix + "_2")
                                .receiver("13800138002")
                                .renderedContent("群发内容2")
                                .build(),
                        BatchDispatchItem.builder()
                                .messageId("MSG_BATCH_TEST_" + suffix + "_3")
                                .bizId("BIZ_BATCH_TEST_" + suffix + "_3")
                                .receiver("13800138003")
                                .renderedContent("群发内容3")
                                .build()))
                .build();
    }

    @Test
    void shouldInsertAndDispatchAllItemsNormally() {
        AtomicInteger seq = new AtomicInteger();
        when(smsSender.send(any())).thenAnswer(inv ->
                ChannelSendResult.of("VENDOR_A", "VA_B_" + seq.incrementAndGet()));

        processor.process(sampleBatch("TASK_NORM", "N"), 0, 2);

        assertEquals(3, seq.get());
        for (int i = 1; i <= 3; i++) {
            MsgRecord record = msgRecordMapper.selectByMessageId("MSG_BATCH_TEST_N_" + i);
            assertEquals(MsgStatus.VENDOR_ACCEPTED, record.getStatus());
            assertEquals("VENDOR_A", record.getVendorCode());
        }
    }

    @Test
    void shouldSkipAlreadySentItemsOnBatchRedelivery() {
        AtomicInteger calls = new AtomicInteger();
        when(smsSender.send(any())).thenAnswer(inv -> {
            MessageDispatchTask task = inv.getArgument(0);
            int n = calls.incrementAndGet();
            if ("MSG_BATCH_TEST_R_2".equals(task.getMessageId()) && n == 2) {
                throw new BizException(ErrorCode.VENDOR_REJECTED, "HTTP 500");
            }
            return ChannelSendResult.of("VENDOR_A", "VA_R_" + n);
        });

        BatchDispatchMessage batch = sampleBatch("TASK_RETRY", "R");
        assertThrows(BizException.class, () -> processor.process(batch, 0, 2));
        assertEquals(MsgStatus.VENDOR_ACCEPTED,
                msgRecordMapper.selectByMessageId("MSG_BATCH_TEST_R_1").getStatus());
        assertEquals(MsgStatus.ACCEPTED,
                msgRecordMapper.selectByMessageId("MSG_BATCH_TEST_R_2").getStatus());

        // 重投同一批次：第 1 条已处于 20 直接跳过，仅重发第 2 条并继续发送第 3 条
        processor.process(batch, 1, 2);

        assertEquals(4, calls.get(), "第1条不得重复调用供应商，总调用次数应为 1(成功)+1(失败)+1(重试成功)+1(第3条)=4");
        for (int i = 1; i <= 3; i++) {
            assertEquals(MsgStatus.VENDOR_ACCEPTED,
                    msgRecordMapper.selectByMessageId("MSG_BATCH_TEST_R_" + i).getStatus());
        }
    }

    @Test
    void shouldAbortWholeBatchAndRecordFailedWhenPreCancelled() {
        when(taskCancelChecker.isCancelled("TASK_PRE_CANCEL")).thenReturn(true);

        processor.process(sampleBatch("TASK_PRE_CANCEL", "PC"), 0, 2);

        verify(smsSender, never()).send(any());
        for (int i = 1; i <= 3; i++) {
            MsgRecord record = msgRecordMapper.selectByMessageId("MSG_BATCH_TEST_PC_" + i);
            assertEquals(MsgStatus.FAILED, record.getStatus());
            assertEquals(BatchDispatchProcessor.TASK_CANCELLED_REASON, record.getFailReason());
        }
    }

    @Test
    void shouldInterruptMidBatchAndPreserveAlreadySentItemsWhenCancelled() {
        AtomicInteger sent = new AtomicInteger();
        when(smsSender.send(any())).thenAnswer(inv ->
                ChannelSendResult.of("VENDOR_A", "VA_MC_" + sent.incrementAndGet()));
        // 第 1 条发出后立即命中撤回标记
        when(taskCancelChecker.isCancelled("TASK_MID_CANCEL"))
                .thenAnswer(inv -> sent.get() >= 1);

        processor.process(sampleBatch("TASK_MID_CANCEL", "MC"), 0, 2);

        assertEquals(1, sent.get(), "撤回后本批剩余消息不得再调用供应商");
        assertEquals(MsgStatus.VENDOR_ACCEPTED,
                msgRecordMapper.selectByMessageId("MSG_BATCH_TEST_MC_1").getStatus());
        for (int i = 2; i <= 3; i++) {
            MsgRecord record = msgRecordMapper.selectByMessageId("MSG_BATCH_TEST_MC_" + i);
            assertEquals(MsgStatus.FAILED, record.getStatus());
            assertEquals(BatchDispatchProcessor.TASK_CANCELLED_REASON, record.getFailReason());
        }
    }

    @Test
    void shouldTransitionPendingAcceptedRowsToFailedOnCancelledRedelivery() {
        // 先模拟第 1 次投递：第 1 条成功(20)，第 2 条失败退回 10
        AtomicInteger calls = new AtomicInteger();
        when(smsSender.send(any())).thenAnswer(inv -> {
            int n = calls.incrementAndGet();
            if (n == 2) {
                throw new BizException(ErrorCode.VENDOR_REJECTED, "HTTP 500");
            }
            return ChannelSendResult.of("VENDOR_A", "VA_RC_" + n);
        });
        BatchDispatchMessage batch = sampleBatch("TASK_REDELIVER_CANCEL", "RC");
        assertThrows(BizException.class, () -> processor.process(batch, 0, 2));

        // 重投前任务被撤回
        when(taskCancelChecker.isCancelled("TASK_REDELIVER_CANCEL")).thenReturn(true);
        processor.process(batch, 1, 2);

        assertEquals(2, calls.get(), "撤回后的重投不得再调用供应商");
        assertEquals(MsgStatus.VENDOR_ACCEPTED,
                msgRecordMapper.selectByMessageId("MSG_BATCH_TEST_RC_1").getStatus());
        MsgRecord second = msgRecordMapper.selectByMessageId("MSG_BATCH_TEST_RC_2");
        assertEquals(MsgStatus.FAILED, second.getStatus());
        assertEquals(BatchDispatchProcessor.TASK_CANCELLED_REASON, second.getFailReason());
        MsgRecord third = msgRecordMapper.selectByMessageId("MSG_BATCH_TEST_RC_3");
        assertEquals(MsgStatus.FAILED, third.getStatus());
        assertEquals(BatchDispatchProcessor.TASK_CANCELLED_REASON, third.getFailReason());
    }
}
