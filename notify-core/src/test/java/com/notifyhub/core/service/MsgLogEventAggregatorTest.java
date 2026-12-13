package com.notifyhub.core.service;

import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mq.BatchDispatchItem;
import com.notifyhub.core.mq.BatchDispatchMessage;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MsgLogEvent;
import com.notifyhub.core.service.MsgLogEventAggregator.AggregatedBatch;
import com.notifyhub.core.service.MsgLogEventAggregator.MergedLogEvent;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MsgLogEventAggregator} 纯内存单元测试：验证批次内聚合、单向状态机、
 * 终态互斥、45 超时收敛、同批 vendorMsgId 关联以及非法事件隔离。
 */
class MsgLogEventAggregatorTest {

    @Test
    void shouldEnforceOneWayStateMachineTransitionMatrix() {
        // 10/15 可推进至 20/30/40/45，不得回退或自推进
        assertFalse(MsgLogEventAggregator.canTransition(MsgStatus.ACCEPTED, MsgStatus.ACCEPTED));
        assertTrue(MsgLogEventAggregator.canTransition(MsgStatus.ACCEPTED, MsgStatus.VENDOR_ACCEPTED));
        assertTrue(MsgLogEventAggregator.canTransition(MsgStatus.ACCEPTED, MsgStatus.DELIVERED));
        assertTrue(MsgLogEventAggregator.canTransition(MsgStatus.ACCEPTED, MsgStatus.FAILED));
        assertTrue(MsgLogEventAggregator.canTransition(MsgStatus.ACCEPTED, MsgStatus.UNKNOWN));
        assertTrue(MsgLogEventAggregator.canTransition(MsgStatus.SENDING, MsgStatus.VENDOR_ACCEPTED));
        assertTrue(MsgLogEventAggregator.canTransition(MsgStatus.SENDING, MsgStatus.UNKNOWN));

        // 20 可推进至 30/40，不得回退 10/20 或被 45 覆盖
        assertFalse(MsgLogEventAggregator.canTransition(MsgStatus.VENDOR_ACCEPTED, MsgStatus.ACCEPTED));
        assertFalse(MsgLogEventAggregator.canTransition(MsgStatus.VENDOR_ACCEPTED, MsgStatus.VENDOR_ACCEPTED));
        assertFalse(MsgLogEventAggregator.canTransition(MsgStatus.VENDOR_ACCEPTED, MsgStatus.UNKNOWN));
        assertTrue(MsgLogEventAggregator.canTransition(MsgStatus.VENDOR_ACCEPTED, MsgStatus.DELIVERED));
        assertTrue(MsgLogEventAggregator.canTransition(MsgStatus.VENDOR_ACCEPTED, MsgStatus.FAILED));

        // 45 结果未知属于非终态：可推进至 30/40，不得被 10/20/45 覆盖
        assertFalse(MsgLogEventAggregator.canTransition(MsgStatus.UNKNOWN, MsgStatus.ACCEPTED));
        assertFalse(MsgLogEventAggregator.canTransition(MsgStatus.UNKNOWN, MsgStatus.VENDOR_ACCEPTED));
        assertFalse(MsgLogEventAggregator.canTransition(MsgStatus.UNKNOWN, MsgStatus.UNKNOWN));
        assertTrue(MsgLogEventAggregator.canTransition(MsgStatus.UNKNOWN, MsgStatus.DELIVERED));
        assertTrue(MsgLogEventAggregator.canTransition(MsgStatus.UNKNOWN, MsgStatus.FAILED));

        // 30 与 40 均为不可逆终态，且互不覆盖
        for (int target : List.of(10, 15, 20, 30, 40, 45)) {
            assertFalse(MsgLogEventAggregator.canTransition(MsgStatus.DELIVERED, target),
                    "终态 30 不应再流转到 " + target);
            assertFalse(MsgLogEventAggregator.canTransition(MsgStatus.FAILED, target),
                    "终态 40 不应再流转到 " + target);
        }
    }

    @Test
    void shouldMergeNormalAndReverseOrderCreateAndTransitionsIntoSingleUpsert() {
        MsgLogEvent create10 = createEvent("MSG_ORDER_1", "BIZ_ORDER_1");
        MsgLogEvent accept20 = MsgLogEvent.vendorAccepted("MSG_ORDER_1", "VENDOR_A", "VA_1");
        MsgLogEvent deliver30 = MsgLogEvent.delivered("MSG_ORDER_1", null, "VA_1");

        // 正序：10 -> 20 -> 30
        AggregatedBatch normal = MsgLogEventAggregator.aggregate(List.of(create10, accept20, deliver30));
        assertEquals(1, normal.createEvents().size());
        assertTrue(normal.messageIdTransitions().isEmpty());
        MergedLogEvent normalMerged = normal.createEvents().get(0);
        assertEquals("MSG_ORDER_1", normalMerged.messageId());
        assertEquals("BIZ_ORDER_1", normalMerged.bizId());
        assertEquals("SMS_LOGIN_OTP", normalMerged.templateCode());
        assertEquals("SMS", normalMerged.channelType());
        assertEquals(1, normalMerged.priority());
        assertEquals("13800138000", normalMerged.receiver());
        assertEquals("您的登录验证码是 123456", normalMerged.renderedContent());
        assertEquals("VENDOR_A", normalMerged.vendorCode());
        assertEquals("VA_1", normalMerged.vendorMsgId());
        assertEquals(MsgStatus.DELIVERED, normalMerged.status());
        assertNull(normalMerged.failReason());
        assertNull(normalMerged.errorCode());

        // 完全逆序：30(缺 vendorCode) -> 20(带 vendorCode) -> 10(CREATE)
        MsgLogEvent deliver30NoVendor = MsgLogEvent.delivered("MSG_ORDER_2", null, null);
        MsgLogEvent accept20Full = MsgLogEvent.vendorAccepted("MSG_ORDER_2", "VENDOR_B", "VB_2");
        MsgLogEvent create10Late = createEvent("MSG_ORDER_2", "BIZ_ORDER_2");

        AggregatedBatch reversed = MsgLogEventAggregator.aggregate(List.of(deliver30NoVendor, accept20Full, create10Late));
        assertEquals(1, reversed.createEvents().size());
        assertTrue(reversed.messageIdTransitions().isEmpty());
        MergedLogEvent reversedMerged = reversed.createEvents().get(0);
        assertTrue(reversedMerged.hasCreate());
        assertEquals("BIZ_ORDER_2", reversedMerged.bizId());
        assertEquals("13800138000", reversedMerged.receiver());
        assertEquals(MsgStatus.DELIVERED, reversedMerged.status());
        assertEquals("VENDOR_B", reversedMerged.vendorCode(), "迟到的 20 应补齐 30 缺失的 vendorCode 而不回退状态");
        assertEquals("VB_2", reversedMerged.vendorMsgId(), "迟到的 20 应补齐 30 缺失的 vendorMsgId 而不回退状态");
        assertNull(reversedMerged.failReason());
    }

    @Test
    void shouldKeepFirstTerminalStateAndPrevent30And40MutualOverwrite() {
        // 30 先到，后续 40 失败与 20 干扰均不得覆盖
        AggregatedBatch deliveredFirst = MsgLogEventAggregator.aggregate(List.of(
                createEvent("MSG_TERM_30", "BIZ_TERM_30"),
                MsgLogEvent.vendorAccepted("MSG_TERM_30", "VENDOR_A", "VA_30"),
                MsgLogEvent.delivered("MSG_TERM_30", "VENDOR_A", "VA_30"),
                MsgLogEvent.failed("MSG_TERM_30", "VENDOR_B", "VB_FAKE", 5001, "干扰失败", false),
                MsgLogEvent.vendorAccepted("MSG_TERM_30", "VENDOR_A", "VA_30")));

        MergedLogEvent merged30 = deliveredFirst.createEvents().get(0);
        assertEquals(MsgStatus.DELIVERED, merged30.status());
        assertEquals("VENDOR_A", merged30.vendorCode());
        assertEquals("VA_30", merged30.vendorMsgId());
        assertNull(merged30.failReason(), "被拒绝的 40 不得污染 30 的 failReason");
        assertNull(merged30.errorCode());

        // 40 先到，后续 30 与 20 均不得覆盖
        AggregatedBatch failedFirst = MsgLogEventAggregator.aggregate(List.of(
                createEvent("MSG_TERM_40", "BIZ_TERM_40"),
                MsgLogEvent.failed("MSG_TERM_40", "VENDOR_A", "VA_40", null, "号码停机", false),
                MsgLogEvent.delivered("MSG_TERM_40", "VENDOR_B", "VB_40"),
                MsgLogEvent.vendorAccepted("MSG_TERM_40", "VENDOR_A", "VA_40")));

        MergedLogEvent merged40 = failedFirst.createEvents().get(0);
        assertEquals(MsgStatus.FAILED, merged40.status());
        assertEquals("VENDOR_A", merged40.vendorCode());
        assertEquals("VA_40", merged40.vendorMsgId());
        assertEquals("号码停机", merged40.failReason());
    }

    @Test
    void shouldAllowUnknown45ToConvergeTo30Or40AndClearStaleErrorFields() {
        // 10 -> 45 -> 30：应收敛为 30 并清空超时遗留错误码与失败原因
        AggregatedBatch convergedTo30 = MsgLogEventAggregator.aggregate(List.of(
                createEvent("MSG_UNK_1", "BIZ_UNK_1"),
                MsgLogEvent.unknown("MSG_UNK_1", "VENDOR_A", ErrorCode.VENDOR_TIMEOUT.getCode(), "读超时", 30L),
                MsgLogEvent.delivered("MSG_UNK_1", "VENDOR_A", "VA_UNK_1")));

        MergedLogEvent merged30 = convergedTo30.createEvents().get(0);
        assertEquals(MsgStatus.DELIVERED, merged30.status());
        assertEquals("VENDOR_A", merged30.vendorCode());
        assertEquals("VA_UNK_1", merged30.vendorMsgId());
        assertNull(merged30.failReason());
        assertNull(merged30.errorCode());
        assertNull(merged30.initialQueryDelaySeconds());

        // 30 先到、45 后到：保持 30 不回退
        AggregatedBatch deliveredBeforeUnknown = MsgLogEventAggregator.aggregate(List.of(
                MsgLogEvent.delivered("MSG_UNK_2", "VENDOR_A", "VA_UNK_2"),
                MsgLogEvent.unknown("MSG_UNK_2", "VENDOR_A", ErrorCode.VENDOR_TIMEOUT.getCode(), "晚到超时", 30L)));

        MergedLogEvent merged2 = deliveredBeforeUnknown.messageIdTransitions().get(0);
        assertEquals(MsgStatus.DELIVERED, merged2.status());
        assertNull(merged2.failReason());
        assertNull(merged2.errorCode());

        // 20 先到、45 后到：保持 20 不被 45 覆盖
        AggregatedBatch acceptedBeforeUnknown = MsgLogEventAggregator.aggregate(List.of(
                MsgLogEvent.vendorAccepted("MSG_UNK_3", "VENDOR_A", "VA_UNK_3"),
                MsgLogEvent.unknown("MSG_UNK_3", "VENDOR_A", ErrorCode.VENDOR_TIMEOUT.getCode(), "超时", 30L)));

        MergedLogEvent merged3 = acceptedBeforeUnknown.messageIdTransitions().get(0);
        assertEquals(MsgStatus.VENDOR_ACCEPTED, merged3.status());
        assertNull(merged3.failReason());
    }

    @Test
    void shouldLinkVendorMsgIdOnlyCallbackToSameBatchMessageIdRegardlessOfOrder() {
        // 30 仅传 vendorMsgId 且排在 20 之前，仍应通过两遍扫描关联为同一条 messageId 推进
        AggregatedBatch batch = MsgLogEventAggregator.aggregate(List.of(
                MsgLogEvent.delivered(null, null, "VA_LINK_1"),
                MsgLogEvent.vendorAccepted("MSG_LINK_1", "VENDOR_A", "VA_LINK_1")));

        assertTrue(batch.createEvents().isEmpty());
        assertTrue(batch.vendorMsgIdTransitions().isEmpty());
        assertEquals(1, batch.messageIdTransitions().size());

        MergedLogEvent merged = batch.messageIdTransitions().get(0);
        assertEquals("MSG_LINK_1", merged.messageId());
        assertEquals("VENDOR_A", merged.vendorCode());
        assertEquals("VA_LINK_1", merged.vendorMsgId());
        assertEquals(MsgStatus.DELIVERED, merged.status());
    }

    @Test
    void shouldAggregateStandaloneVendorMsgIdOnlyTransitionsAndPreserveMaxRedeliveryCount() {
        MsgLogEvent first = MsgLogEvent.delivered(null, "VENDOR_B", "VB_ONLY_1");
        first.setRedeliveryCount(2);
        MsgLogEvent second = MsgLogEvent.failed(null, "VENDOR_B", "VB_ONLY_1", null, "干扰失败", false);
        second.setRedeliveryCount(1);

        AggregatedBatch batch = MsgLogEventAggregator.aggregate(List.of(first, second));
        assertTrue(batch.createEvents().isEmpty());
        assertTrue(batch.messageIdTransitions().isEmpty());
        assertEquals(1, batch.vendorMsgIdTransitions().size());

        MergedLogEvent merged = batch.vendorMsgIdTransitions().get(0);
        assertNull(merged.messageId());
        assertEquals("VB_ONLY_1", merged.vendorMsgId());
        assertEquals(MsgStatus.DELIVERED, merged.status());
        assertEquals(2, merged.redeliveryCount());
        assertNull(merged.failReason());
    }

    @Test
    void shouldMergeBatchCancelledCreateAndSortOutputsDeterministically() {
        BatchDispatchMessage batchMsg = BatchDispatchMessage.builder()
                .taskId("TASK_1")
                .batchNo(1)
                .templateCode("SMS_MARKETING")
                .channelType("SMS")
                .priority(2)
                .expireAtMillis(System.currentTimeMillis() + 60_000L)
                .build();
        BatchDispatchItem itemB = BatchDispatchItem.builder()
                .messageId("MSG_Z_2").bizId("TASK_1_2").receiver("13800138002").renderedContent("文案2").build();
        BatchDispatchItem itemA = BatchDispatchItem.builder()
                .messageId("MSG_A_1").bizId("TASK_1_1").receiver("13800138001").renderedContent("文案1").build();

        AggregatedBatch batch = MsgLogEventAggregator.aggregate(List.of(
                MsgLogEvent.accepted(batchMsg, itemB),
                MsgLogEvent.batchCancelled(batchMsg, itemB, "群发任务已撤回"),
                MsgLogEvent.batchCancelled(batchMsg, itemA, "群发任务已撤回")));

        assertEquals(2, batch.createEvents().size());
        assertEquals(List.of("MSG_A_1", "MSG_Z_2"),
                batch.createEvents().stream().map(MergedLogEvent::messageId).toList());
        assertEquals(MsgStatus.FAILED, batch.createEvents().get(1).status());
        assertEquals("群发任务已撤回", batch.createEvents().get(1).failReason());
    }

    @Test
    void shouldIsolateMalformedOrIncompleteEventsWithoutAffectingValidOnes() {
        MsgLogEvent badStatus = MsgLogEvent.builder()
                .eventType(MsgLogEvent.TYPE_TRANSITION)
                .messageId("MSG_BAD_STATUS")
                .status(99)
                .build();
        MsgLogEvent missingIds = MsgLogEvent.builder()
                .eventType(MsgLogEvent.TYPE_TRANSITION)
                .status(MsgStatus.DELIVERED)
                .build();
        MsgLogEvent incompleteCreate = MsgLogEvent.builder()
                .eventType(MsgLogEvent.TYPE_CREATE)
                .messageId("MSG_BAD_CREATE")
                .status(MsgStatus.ACCEPTED)
                .build();
        MsgLogEvent strayTransition10 = MsgLogEvent.builder()
                .eventType(MsgLogEvent.TYPE_TRANSITION)
                .messageId("MSG_STRAY_10")
                .status(MsgStatus.ACCEPTED)
                .build();
        MsgLogEvent valid = MsgLogEvent.delivered("MSG_VALID", "VENDOR_A", "VA_VALID");

        AggregatedBatch batch = MsgLogEventAggregator.aggregate(
                Arrays.asList(null, badStatus, missingIds, incompleteCreate, strayTransition10, valid));

        assertEquals(5, batch.skippedInvalidCount());
        assertEquals(1, batch.messageIdTransitions().size());
        assertEquals("MSG_VALID", batch.messageIdTransitions().get(0).messageId());
    }

    private MsgLogEvent createEvent(String messageId, String bizId) {
        MessageDispatchTask task = MessageDispatchTask.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("您的登录验证码是 123456")
                .createdAtMillis(System.currentTimeMillis())
                .expireAtMillis(System.currentTimeMillis() + 60_000L)
                .build();
        return MsgLogEvent.accepted(task);
    }
}
