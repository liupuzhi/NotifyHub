package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.LogBusProperties;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.mq.BatchDispatchItem;
import com.notifyhub.core.mq.BatchDispatchMessage;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MsgLogEvent;
import com.notifyhub.core.mq.MsgLogEventPublisher;
import com.notifyhub.core.mq.consumer.LogArchiveConsumer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.LifecycleProcessor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * {@link LogArchiveService} 真实 MySQL 集成测试：验证真批处理多值 UPSERT、同批合并、
 * 单向状态机防乱序（30/40 终态互斥、45 超时收敛、迟到 20 拦截、uk_biz_id 防误覆写）、
 * 跨批次乱序阶梯延迟重投闭环、纯 vendorMsgId 回执归档以及 {@link LogArchiveConsumer} 自动装配。
 */
@SpringBootTest
@ActiveProfiles("test")
class LogArchiveServiceIntegrationTest {

    private static final String MSG_PREFIX = "MSG_ARCH_IT_";
    private static final String BIZ_PREFIX = "BIZ_ARCH_IT_";

    @Autowired
    private LogArchiveService logArchiveService;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private LogBusProperties logBusProperties;

    @Autowired
    private StatusReaperProperties statusProperties;

    @MockitoBean
    private MsgLogEventPublisher msgLogEventPublisher;

    @BeforeEach
    @AfterEach
    void cleanup() {
        msgRecordMapper.delete(Wrappers.<MsgRecord>lambdaQuery()
                .likeRight(MsgRecord::getMessageId, MSG_PREFIX));
        msgRecordMapper.delete(Wrappers.<MsgRecord>lambdaQuery()
                .likeRight(MsgRecord::getBizId, BIZ_PREFIX));
        clearInvocations(msgLogEventPublisher);
    }

    @Test
    void shouldRewriteMultiRowCreateUpsertAndPersistAllColumnsAccurately() {
        int count = 8; // > 3 触发 Connector/J 多值 INSERT 重写
        List<MsgLogEvent> events = new ArrayList<>(count);
        long expireAt = System.currentTimeMillis() + 60_000L;
        for (int i = 0; i < count; i++) {
            events.add(createEvent(MSG_PREFIX + "UPSERT_" + i, BIZ_PREFIX + "UPSERT_" + i, "SMS", 1, expireAt));
        }

        // 直接核实 batchUpsertCreates 触发多值重写返回 SUCCESS_NO_INFO (-2)
        MsgLogEventAggregator.AggregatedBatch aggregated = MsgLogEventAggregator.aggregate(events);
        int[] counts = transactionTemplate.execute(st -> logArchiveService.batchUpsertCreates(aggregated.createEvents()));
        assertNotNull(counts);
        assertEquals(count, counts.length);
        for (int c : counts) {
            assertEquals(Statement.SUCCESS_NO_INFO, c,
                    "开启 rewriteBatchedStatements=true 后多行 UPSERT 应重写为多值 INSERT 并返回 -2");
        }

        MsgRecord first = msgRecordMapper.selectByMessageId(MSG_PREFIX + "UPSERT_0");
        assertNotNull(first);
        assertEquals(BIZ_PREFIX + "UPSERT_0", first.getBizId());
        assertEquals("SMS_LOGIN_OTP", first.getTemplateCode());
        assertEquals("SMS", first.getChannelType());
        assertEquals(1, first.getPriority());
        assertEquals("13800138000", first.getReceiver());
        assertEquals("您的登录验证码是 123456", first.getRenderedContent());
        assertEquals(MsgStatus.ACCEPTED, first.getStatus());
        assertNotNull(first.getExpireTime());
        assertNull(first.getVendorCode());
        assertNull(first.getVendorMsgId());
        assertNull(first.getFailReason());
        assertNull(first.getErrorCode());
    }

    @Test
    void shouldMergeSameBatchReverseOrderAndEnforceUpsertOneWayAndBizIdProtection() {
        long expireAt = System.currentTimeMillis() + 60_000L;

        // 批次 1：同一批次内逆序到达 30(无 vendorCode) -> 20(有 vendorCode/vendorMsgId) -> 10(CREATE) -> 40 干扰
        logArchiveService.archiveBatch(List.of(
                MsgLogEvent.delivered(MSG_PREFIX + "M1", null, null),
                MsgLogEvent.vendorAccepted(MSG_PREFIX + "M1", "VENDOR_A", "VA_M1"),
                createEvent(MSG_PREFIX + "M1", BIZ_PREFIX + "M1", "SMS", 1, expireAt),
                MsgLogEvent.failed(MSG_PREFIX + "M1", "VENDOR_B", "VB_FAKE", 5001, "晚到失败干扰", false),
                // 同时插入一条初始 10，验证后续同 messageId 的 40(CREATE batchCancelled) 可正常推进
                createEvent(MSG_PREFIX + "M2", BIZ_PREFIX + "M2", "SMS", 2, expireAt)));

        MsgRecord m1 = msgRecordMapper.selectByMessageId(MSG_PREFIX + "M1");
        assertNotNull(m1);
        assertEquals(MsgStatus.DELIVERED, m1.getStatus());
        assertEquals("VENDOR_A", m1.getVendorCode());
        assertEquals("VA_M1", m1.getVendorMsgId());
        assertNull(m1.getFailReason());
        assertNull(m1.getErrorCode());

        // 批次 2：
        // - M1 已终态 30，再收到重复 10(CREATE) 与 40(CREATE) 绝不回退或污染；
        // - M2 当前为 10，收到同 messageId 的 40(batchCancelled CREATE) 应由 ON DUPLICATE KEY UPDATE 推进至 40；
        // - M3 使用与 M1 相同的 bizId 但不同 messageId（模拟 Redis 过期重放撞 uk_biz_id）：不得报错且绝不修改 M1！
        BatchDispatchMessage batchMsg = BatchDispatchMessage.builder()
                .taskId("TASK_ARCH").batchNo(1).templateCode("SMS_LOGIN_OTP")
                .channelType("SMS").priority(2).expireAtMillis(expireAt).build();
        BatchDispatchItem m2Cancel = BatchDispatchItem.builder()
                .messageId(MSG_PREFIX + "M2").bizId(BIZ_PREFIX + "M2")
                .receiver("13800138000").renderedContent("您的登录验证码是 123456").build();
        BatchDispatchItem m1CancelConflict = BatchDispatchItem.builder()
                .messageId(MSG_PREFIX + "M1").bizId(BIZ_PREFIX + "M1")
                .receiver("13800138000").renderedContent("您的登录验证码是 123456").build();
        BatchDispatchItem bizIdCollision = BatchDispatchItem.builder()
                .messageId(MSG_PREFIX + "M3_COLLISION").bizId(BIZ_PREFIX + "M2")
                .receiver("13800138009").renderedContent("冲突文案").build();

        logArchiveService.archiveBatch(List.of(
                createEvent(MSG_PREFIX + "M1", BIZ_PREFIX + "M1", "SMS", 1, expireAt),
                MsgLogEvent.batchCancelled(batchMsg, m1CancelConflict, "群发任务已撤回"),
                MsgLogEvent.batchCancelled(batchMsg, m2Cancel, "群发任务已撤回"),
                MsgLogEvent.batchCancelled(batchMsg, bizIdCollision, "冲突原因不应覆盖M2")));

        MsgRecord m1After = msgRecordMapper.selectByMessageId(MSG_PREFIX + "M1");
        assertEquals(MsgStatus.DELIVERED, m1After.getStatus(), "终态 30 不得被重复 CREATE 覆盖");
        assertEquals("VA_M1", m1After.getVendorMsgId());
        assertNull(m1After.getFailReason());

        MsgRecord m2After = msgRecordMapper.selectByMessageId(MSG_PREFIX + "M2");
        assertEquals(MsgStatus.FAILED, m2After.getStatus(), "10 收到同 messageId 的 40 撤回建单应推进为 40");
        assertEquals("群发任务已撤回", m2After.getFailReason());
        assertNull(msgRecordMapper.selectByMessageId(MSG_PREFIX + "M3_COLLISION"),
                "撞 uk_biz_id 的不同 messageId 不应新增也不应破坏原有记录");

        verifyNoInteractions(msgLogEventPublisher);
    }

    @Test
    void shouldHandleBatchTransitionsIncludingUnknown45ConvergenceAndAutoRetrySchedule() {
        long futureExpire = System.currentTimeMillis() + 3600_000L;
        long pastExpire = System.currentTimeMillis() - 60_000L;

        // 批次 1：建立 4 条 10 初始流水
        logArchiveService.archiveBatch(List.of(
                createEvent(MSG_PREFIX + "TR_SMS", BIZ_PREFIX + "TR_SMS", "SMS", 1, futureExpire),
                createEvent(MSG_PREFIX + "TR_UNK", BIZ_PREFIX + "TR_UNK", "SMS", 1, futureExpire),
                createEvent(MSG_PREFIX + "TR_RETRY_OK", BIZ_PREFIX + "TR_RETRY_OK", "SMS", 2, futureExpire),
                createEvent(MSG_PREFIX + "TR_RETRY_EXP", BIZ_PREFIX + "TR_RETRY_EXP", "SMS", 2, pastExpire)));

        // 批次 2：混合 20 / 45 / 40(含自动重投调度) 批量条件更新
        logArchiveService.archiveBatch(List.of(
                MsgLogEvent.vendorAccepted(MSG_PREFIX + "TR_SMS", "VENDOR_A", "VA_TR_1"),
                MsgLogEvent.unknown(MSG_PREFIX + "TR_UNK", "VENDOR_B",
                        ErrorCode.VENDOR_TIMEOUT.getCode(), "调用 VENDOR_B 读超时", 30L),
                MsgLogEvent.failed(MSG_PREFIX + "TR_RETRY_OK", null, null,
                        ErrorCode.VENDOR_REJECTED.getCode(), "HTTP 500", true),
                MsgLogEvent.failed(MSG_PREFIX + "TR_RETRY_EXP", null, null,
                        ErrorCode.VENDOR_REJECTED.getCode(), "HTTP 500 已过期", true)));

        MsgRecord trSms = msgRecordMapper.selectByMessageId(MSG_PREFIX + "TR_SMS");
        assertEquals(MsgStatus.VENDOR_ACCEPTED, trSms.getStatus());
        assertEquals("VENDOR_A", trSms.getVendorCode());
        assertEquals("VA_TR_1", trSms.getVendorMsgId());

        MsgRecord trUnk = msgRecordMapper.selectByMessageId(MSG_PREFIX + "TR_UNK");
        assertEquals(MsgStatus.UNKNOWN, trUnk.getStatus());
        assertEquals("VENDOR_B", trUnk.getVendorCode());
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), trUnk.getErrorCode());
        assertNotNull(trUnk.getNextQueryTime(), "落 45 结果未知应排入首次主动查单时间");

        MsgRecord trRetryOk = msgRecordMapper.selectByMessageId(MSG_PREFIX + "TR_RETRY_OK");
        assertEquals(MsgStatus.FAILED, trRetryOk.getStatus());
        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), trRetryOk.getErrorCode());
        assertNotNull(trRetryOk.getNextRetryTime(), "低优未过期且允许自动重投应写入 next_retry_time");

        MsgRecord trRetryExp = msgRecordMapper.selectByMessageId(MSG_PREFIX + "TR_RETRY_EXP");
        assertEquals(MsgStatus.FAILED, trRetryExp.getStatus());
        assertNull(trRetryExp.getNextRetryTime(), "已超过 expire_time 的 40 不应排入后台自动重投");

        // 批次 3：
        // - TR_SMS (20) 收到 45 超时干扰 -> 保持 20，零重投；
        // - TR_UNK (45) 收到 30 送达回执 -> 推进为 30 且清空 error_code / fail_reason / next_query_time；
        // - TR_RETRY_OK (40) 收到 30 干扰 -> 保持 40（终态互斥），零重投！
        logArchiveService.archiveBatch(List.of(
                MsgLogEvent.unknown(MSG_PREFIX + "TR_SMS", "VENDOR_A", ErrorCode.VENDOR_TIMEOUT.getCode(), "干扰45", 30L),
                MsgLogEvent.delivered(MSG_PREFIX + "TR_UNK", "VENDOR_B", "VB_TR_UNK"),
                MsgLogEvent.delivered(MSG_PREFIX + "TR_RETRY_OK", "VENDOR_A", "VA_FAKE")));

        assertEquals(MsgStatus.VENDOR_ACCEPTED, msgRecordMapper.selectByMessageId(MSG_PREFIX + "TR_SMS").getStatus());

        MsgRecord unkConverged = msgRecordMapper.selectByMessageId(MSG_PREFIX + "TR_UNK");
        assertEquals(MsgStatus.DELIVERED, unkConverged.getStatus(), "45 结果未知必须能被 30 权威回执收敛");
        assertEquals("VB_TR_UNK", unkConverged.getVendorMsgId());
        assertNull(unkConverged.getFailReason());
        assertNull(unkConverged.getErrorCode());
        assertNull(unkConverged.getNextQueryTime());

        assertEquals(MsgStatus.FAILED, msgRecordMapper.selectByMessageId(MSG_PREFIX + "TR_RETRY_OK").getStatus(),
                "终态 40 不得被 30 覆盖");

        verifyNoInteractions(msgLogEventPublisher);
    }

    @Test
    void shouldRejectRepeatedAndInterferenceCallbacksWithoutDelayRedeliveryWhenTerminal() {
        long expireAt = System.currentTimeMillis() + 60_000L;
        logArchiveService.archiveBatch(List.of(
                createEvent(MSG_PREFIX + "REPLAY_1", BIZ_PREFIX + "REPLAY_1", "SMS", 1, expireAt),
                MsgLogEvent.vendorAccepted(MSG_PREFIX + "REPLAY_1", "VENDOR_A", "VA_REPLAY_1"),
                MsgLogEvent.delivered(MSG_PREFIX + "REPLAY_1", "VENDOR_A", "VA_REPLAY_1")));

        // 模拟 5 次跨批次重放回调（夹杂 40 失败、20 通道已受理、30 重复送达）
        for (MsgLogEvent replay : List.of(
                MsgLogEvent.failed(MSG_PREFIX + "REPLAY_1", "VENDOR_A", "VA_REPLAY_1", null, "重放失败干扰1", false),
                MsgLogEvent.vendorAccepted(MSG_PREFIX + "REPLAY_1", "VENDOR_A", "VA_REPLAY_1"),
                MsgLogEvent.delivered(MSG_PREFIX + "REPLAY_1", "VENDOR_A", "VA_REPLAY_1"),
                MsgLogEvent.failed(MSG_PREFIX + "REPLAY_1", "VENDOR_B", "VB_FAKE", null, "重放失败干扰2", false),
                MsgLogEvent.vendorAccepted(MSG_PREFIX + "REPLAY_1", "VENDOR_B", "VB_FAKE"))) {
            logArchiveService.archiveBatch(List.of(replay));
        }

        MsgRecord after = msgRecordMapper.selectByMessageId(MSG_PREFIX + "REPLAY_1");
        assertEquals(MsgStatus.DELIVERED, after.getStatus(), "5 次乱序重放后必须稳稳停留在 30 已送达");
        assertEquals("VENDOR_A", after.getVendorCode());
        assertEquals("VA_REPLAY_1", after.getVendorMsgId());
        assertNull(after.getFailReason());
        verify(msgLogEventPublisher, never()).publishDelayed(any(), anyInt());
    }

    @Test
    void shouldDelayRedeliverCrossBatchOutOfOrder30Before10ThenConvergeAndDropLate20() {
        String msgId = MSG_PREFIX + "OOO_CROSS_1";
        String bizId = BIZ_PREFIX + "OOO_CROSS_1";
        long expireAt = System.currentTimeMillis() + 60_000L;

        // 批次 1：30 回执先于 10 入库事件跨批次到达（DB 尚无记录）-> 触发 delayLevel=1 延迟重投且 redeliveryCount=1
        logArchiveService.archiveBatch(List.of(
                MsgLogEvent.delivered(msgId, "VENDOR_A", "VA_OOO_1")));

        assertNull(msgRecordMapper.selectByMessageId(msgId));
        ArgumentCaptor<MsgLogEvent> captor = ArgumentCaptor.forClass(MsgLogEvent.class);
        verify(msgLogEventPublisher, times(1)).publishDelayed(captor.capture(), eq(1));
        MsgLogEvent redelivered30 = captor.getValue();
        assertEquals(msgId, redelivered30.getMessageId());
        assertEquals(MsgStatus.DELIVERED, redelivered30.getStatus());
        assertEquals("VENDOR_A", redelivered30.getVendorCode());
        assertEquals("VA_OOO_1", redelivered30.getVendorMsgId());
        assertEquals(1, redelivered30.getRedeliveryCount());

        // 批次 2：10 初始流水到达并落库
        logArchiveService.archiveBatch(List.of(createEvent(msgId, bizId, "SMS", 1, expireAt)));
        assertEquals(MsgStatus.ACCEPTED, msgRecordMapper.selectByMessageId(msgId).getStatus());

        // 批次 3：延迟重投的 30 再次到达 -> 成功将 10 推进为 30 完成闭环
        clearInvocations(msgLogEventPublisher);
        logArchiveService.archiveBatch(List.of(redelivered30));
        MsgRecord converged = msgRecordMapper.selectByMessageId(msgId);
        assertEquals(MsgStatus.DELIVERED, converged.getStatus());
        assertEquals("VENDOR_A", converged.getVendorCode());
        assertEquals("VA_OOO_1", converged.getVendorMsgId());
        verify(msgLogEventPublisher, never()).publishDelayed(any(), anyInt());

        // 批次 4：迟到的 20 通道已受理事件到达 -> 更新影响 0 行、查库已为 30，直接拦截丢弃不重投
        logArchiveService.archiveBatch(List.of(MsgLogEvent.vendorAccepted(msgId, "VENDOR_A", "VA_OOO_1")));
        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId(msgId).getStatus());
        verify(msgLogEventPublisher, never()).publishDelayed(any(), anyInt());
    }

    @Test
    void shouldConvergeVendorMsgIdOnlyCallbackAcrossBatchesAndRespectRedeliveryLimit() {
        String msgId = MSG_PREFIX + "VMSG_ONLY_1";
        String bizId = BIZ_PREFIX + "VMSG_ONLY_1";
        String vendorMsgId = "VA_ARCH_ONLY_1";
        long expireAt = System.currentTimeMillis() + 60_000L;

        // 批次 1：仅含 vendorMsgId 的 30 回执先于 20 到达 -> 查无记录 -> 延迟重投
        logArchiveService.archiveBatch(List.of(MsgLogEvent.delivered(null, "VENDOR_A", vendorMsgId)));

        ArgumentCaptor<MsgLogEvent> captor = ArgumentCaptor.forClass(MsgLogEvent.class);
        verify(msgLogEventPublisher).publishDelayed(captor.capture(), eq(1));
        MsgLogEvent delayedCallback = captor.getValue();
        assertNull(delayedCallback.getMessageId());
        assertEquals(vendorMsgId, delayedCallback.getVendorMsgId());
        assertEquals(1, delayedCallback.getRedeliveryCount());

        // 批次 2：10 + 20 落库并回填 vendor_msg_id
        logArchiveService.archiveBatch(List.of(
                createEvent(msgId, bizId, "SMS", 1, expireAt),
                MsgLogEvent.vendorAccepted(msgId, "VENDOR_A", vendorMsgId)));
        assertEquals(MsgStatus.VENDOR_ACCEPTED, msgRecordMapper.selectByMessageId(msgId).getStatus());

        // 批次 3：延迟回执再次到达 -> 按 WHERE vendor_msg_id = ? 条件更新收敛为 30
        clearInvocations(msgLogEventPublisher);
        logArchiveService.archiveBatch(List.of(delayedCallback));
        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId(msgId).getStatus());
        verify(msgLogEventPublisher, never()).publishDelayed(any(), anyInt());

        // 验证孤儿事件（永远无 10 入库）按阶梯延迟 1 -> 2 -> 3 重投，达到上限 3 次后直接放弃不再重投
        String phantomId = MSG_PREFIX + "PHANTOM_404";
        MsgLogEvent current = MsgLogEvent.delivered(phantomId, "VENDOR_A", "VA_PHANTOM");
        for (int expectedLevel : List.of(1, 2, 3)) {
            clearInvocations(msgLogEventPublisher);
            logArchiveService.archiveBatch(List.of(current));
            ArgumentCaptor<MsgLogEvent> stepCaptor = ArgumentCaptor.forClass(MsgLogEvent.class);
            verify(msgLogEventPublisher, times(1)).publishDelayed(stepCaptor.capture(), eq(expectedLevel));
            current = stepCaptor.getValue();
        }
        assertEquals(3, current.getRedeliveryCount());

        // 第 4 次到达（redeliveryCount == 3 >= max 3）：告警放弃，不得再投递 MQ
        clearInvocations(msgLogEventPublisher);
        long droppedBefore = logArchiveService.snapshotStats().outOfOrderDropped();
        logArchiveService.archiveBatch(List.of(current));
        verify(msgLogEventPublisher, never()).publishDelayed(any(), anyInt());
        assertEquals(droppedBefore + 1, logArchiveService.snapshotStats().outOfOrderDropped());
    }

    @Test
    void shouldHandleUpsertFromUnknown45KeepTerminal40ImmutableAndRespectRequeueExhausted() {
        long futureExpire = System.currentTimeMillis() + 3600_000L;

        // 1. 先写入 45（含 fail_reason / error_code / next_query_time）与 40 终态记录
        logArchiveService.archiveBatch(List.of(
                createEvent(MSG_PREFIX + "UP_45", BIZ_PREFIX + "UP_45", "SMS", 1, futureExpire),
                MsgLogEvent.unknown(MSG_PREFIX + "UP_45", "VENDOR_A",
                        ErrorCode.VENDOR_TIMEOUT.getCode(), "读超时", 30L),
                createEvent(MSG_PREFIX + "UP_40", BIZ_PREFIX + "UP_40", "SMS", 2, futureExpire),
                MsgLogEvent.failed(MSG_PREFIX + "UP_40", "VENDOR_A", "VA_UP_40", null, "空号终态", false)));

        MsgRecord up45Before = msgRecordMapper.selectByMessageId(MSG_PREFIX + "UP_45");
        assertEquals(MsgStatus.UNKNOWN, up45Before.getStatus());
        assertNotNull(up45Before.getNextQueryTime());

        // 2. 通过 CREATE + 30 触发 ON DUPLICATE KEY UPDATE：
        //    - UP_45 (45) 应收敛为 30 并清空 fail_reason / error_code / next_query_time；
        //    - UP_40 (40) 必须保持 40 不被 30 覆写！
        logArchiveService.archiveBatch(List.of(
                createEvent(MSG_PREFIX + "UP_45", BIZ_PREFIX + "UP_45", "SMS", 1, futureExpire),
                MsgLogEvent.delivered(MSG_PREFIX + "UP_45", "VENDOR_A", "VA_UP_45"),
                createEvent(MSG_PREFIX + "UP_40", BIZ_PREFIX + "UP_40", "SMS", 2, futureExpire),
                MsgLogEvent.delivered(MSG_PREFIX + "UP_40", "VENDOR_B", "VB_FAKE")));

        MsgRecord up45After = msgRecordMapper.selectByMessageId(MSG_PREFIX + "UP_45");
        assertEquals(MsgStatus.DELIVERED, up45After.getStatus());
        assertEquals("VA_UP_45", up45After.getVendorMsgId());
        assertNull(up45After.getFailReason());
        assertNull(up45After.getErrorCode());
        assertNull(up45After.getNextQueryTime());

        MsgRecord up40After = msgRecordMapper.selectByMessageId(MSG_PREFIX + "UP_40");
        assertEquals(MsgStatus.FAILED, up40After.getStatus(), "ON DUPLICATE KEY UPDATE 下终态 40 不得被 30 覆写");
        assertEquals("空号终态", up40After.getFailReason());
        assertEquals("VA_UP_40", up40After.getVendorMsgId());

        // 3. 验证已达到 maxAutoRequeueCount (3) 的低优记录再落 40(scheduleAutoRetry=true) 时 next_retry_time 必须为 NULL
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(MSG_PREFIX + "REQUEUE_MAX")
                .bizId(BIZ_PREFIX + "REQUEUE_MAX")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(2)
                .receiver("13800138000")
                .renderedContent("活动文案")
                .status(MsgStatus.ACCEPTED)
                .requeueCount(statusProperties.getMaxAutoRequeueCount())
                .expireTime(LocalDateTime.now().plusHours(1))
                .build());

        LogArchiveService.PersistStats statsBefore = logArchiveService.snapshotStats();
        logArchiveService.archiveBatch(List.of(
                MsgLogEvent.failed(MSG_PREFIX + "REQUEUE_MAX", null, null,
                        ErrorCode.VENDOR_REJECTED.getCode(), "重试耗尽", true)));
        LogArchiveService.PersistStats statsAfter = logArchiveService.snapshotStats();

        MsgRecord exhausted = msgRecordMapper.selectByMessageId(MSG_PREFIX + "REQUEUE_MAX");
        assertEquals(MsgStatus.FAILED, exhausted.getStatus());
        assertNull(exhausted.getNextRetryTime(), "requeue_count 已达上限时不应再排入 next_retry_time");
        assertEquals(statsBefore.batchesProcessed() + 1, statsAfter.batchesProcessed());
        assertEquals(statsBefore.transitionUpdatesApplied() + 1, statsAfter.transitionUpdatesApplied());
        verifyNoInteractions(msgLogEventPublisher);
    }

    @Test
    void shouldAutoWireLogArchiveServiceIntoLogArchiveConsumerWhenLogBusEnabled() {
        LifecycleProcessor noOpLifecycle = new LifecycleProcessor() {
            @Override
            public void onRefresh() {
            }

            @Override
            public void onClose() {
            }

            @Override
            public void start() {
            }

            @Override
            public void stop() {
            }

            @Override
            public boolean isRunning() {
                return false;
            }
        };

        new ApplicationContextRunner()
                .withBean("lifecycleProcessor", LifecycleProcessor.class, () -> noOpLifecycle)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(JdbcTemplate.class, () -> jdbcTemplate)
                .withBean(TransactionTemplate.class, () -> transactionTemplate)
                .withBean(MsgLogEventPublisher.class, () -> msgLogEventPublisher)
                .withBean(LogBusProperties.class, () -> logBusProperties)
                .withBean(StatusReaperProperties.class, () -> statusProperties)
                .withPropertyValues(
                        "rocketmq.name-server=127.0.0.1:9876",
                        "notify.mq.consumers-enabled=true",
                        "notify.log-bus.enabled=true")
                .withUserConfiguration(LogArchiveService.class, LogArchiveConsumer.class)
                .run(ctx -> {
                    assertTrue(ctx.containsBean("logArchiveService"));
                    assertTrue(ctx.containsBean("logArchiveConsumer"));
                    assertSame(ctx.getBean(LogArchiveService.class),
                            ctx.getBean(com.notifyhub.core.mq.LogArchiveBatchProcessor.class));
                });
    }

    private MsgLogEvent createEvent(String messageId,
                                    String bizId,
                                    String channelType,
                                    int priority,
                                    long expireAtMillis) {
        MessageDispatchTask task = MessageDispatchTask.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType(channelType)
                .priority(priority)
                .receiver("13800138000")
                .renderedContent("您的登录验证码是 123456")
                .createdAtMillis(System.currentTimeMillis())
                .expireAtMillis(expireAtMillis)
                .build();
        return MsgLogEvent.accepted(task);
    }
}
