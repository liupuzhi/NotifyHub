package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.batch.TaskCancelChecker;
import com.notifyhub.core.client.VendorClient;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.dto.VendorDeliveryQueryResp;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.mq.BatchDispatchProcessor;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MqTopics;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class StuckStatusReaperTest {

    @Autowired
    private StuckStatusReaper reaper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private TemplateCacheService templateCacheService;

    @Autowired
    private CallbackService callbackService;

    @Test
    void shouldMarkStaleHighPrioritySendingAsUnknownWithoutManualReviewAndDropOnExpiry() {
        insert("MSG_STUCK_15", "BIZ_STUCK_15", "SMS", 1, MsgStatus.SENDING);
        backdate("MSG_STUCK_15", 10);

        int marked = reaper.markStaleSendingAsUnknown();

        assertEquals(1, marked);
        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_STUCK_15");
        assertEquals(MsgStatus.UNKNOWN, record.getStatus());
        assertEquals(0, record.getManualReview(), "高优验证码直接丢弃策略下不再挂人工介入");

        backdate("MSG_STUCK_15", 10);
        assertEquals(1, reaper.reapExpiredUnknown());

        MsgRecord dropped = msgRecordMapper.selectByMessageId("MSG_STUCK_15");
        assertEquals(MsgStatus.FAILED, dropped.getStatus());
        assertEquals(0, dropped.getManualReview());
    }

    @Test
    void shouldAutoRequeueStaleEmailSendingDirectlyWithoutWaitingIn45() {
        RocketMQTemplate mockMq = okMockMq();
        StuckStatusReaper isolated = newReaper(mockMq, mock(VendorClient.class), mock(TaskCancelChecker.class), true);

        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_EMAIL_15")
                .bizId("BIZ_EMAIL_15")
                .templateCode("EMAIL_NOTICE")
                .channelType("EMAIL")
                .priority(2)
                .receiver("alice@example.com")
                .renderedContent("账单邮件")
                .status(MsgStatus.SENDING)
                .expireTime(LocalDateTime.now().plusHours(2))
                .build());
        backdate("MSG_EMAIL_15", 10);

        assertEquals(1, isolated.markStaleSendingAsUnknown());

        verify(mockMq).syncSend(eq(MqTopics.EMAIL), any(MessageDispatchTask.class));
        MsgRecord requeued = msgRecordMapper.selectByMessageId("MSG_EMAIL_15");
        assertEquals(MsgStatus.ACCEPTED, requeued.getStatus());
        assertEquals(1, requeued.getRequeueCount());
        assertEquals(0, requeued.getManualReview());
    }

    @Test
    void shouldKeepFreshSendingUntouched() {
        insert("MSG_FRESH_15", "BIZ_FRESH_15", "SMS", 1, MsgStatus.SENDING);

        assertEquals(0, reaper.markStaleSendingAsUnknown());
        assertEquals(MsgStatus.SENDING, msgRecordMapper.selectByMessageId("MSG_FRESH_15").getStatus());
    }

    @Test
    void shouldNotTouchDeliveredRecords() {
        insert("MSG_DONE_30", "BIZ_DONE_30", "SMS", 1, MsgStatus.DELIVERED);
        backdate("MSG_DONE_30", 10);

        assertEquals(0, reaper.markStaleSendingAsUnknown());
        assertEquals(0, reaper.reapExpiredUnknown());
        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId("MSG_DONE_30").getStatus());
    }

    @Test
    void shouldDirectlyDropHighPriorityStaleAndExpiredAcceptedWithoutRequeueing() {
        RocketMQTemplate mockMq = okMockMq();
        StuckStatusReaper isolated = newReaper(mockMq, mock(VendorClient.class), mock(TaskCancelChecker.class), true);

        // 1. 已过期的验证码
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_10_OTP_EXP")
                .bizId("BIZ_10_OTP_EXP")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("验证码 666888")
                .status(MsgStatus.ACCEPTED)
                .expireTime(LocalDateTime.now().minusSeconds(10))
                .build());
        // 2. 未设置 expire_time 但滞留超时的高优短信：按高优直弃策略同样绝不补发
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_10_OTP_STALE")
                .bizId("BIZ_10_OTP_STALE")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("验证码 123456")
                .status(MsgStatus.ACCEPTED)
                .expireTime(LocalDateTime.now().plusHours(1))
                .build());
        backdate("MSG_10_OTP_STALE", 10);

        assertEquals(1, isolated.reapExpiredAccepted());
        assertEquals(1, isolated.requeueStaleAccepted());
        verify(mockMq, never()).syncSend(anyString(), any(Object.class));

        MsgRecord exp = msgRecordMapper.selectByMessageId("MSG_10_OTP_EXP");
        assertEquals(MsgStatus.FAILED, exp.getStatus());
        assertEquals(ErrorCode.MESSAGE_EXPIRED.getCode(), exp.getErrorCode());
        assertEquals(0, exp.getManualReview());

        MsgRecord stale = msgRecordMapper.selectByMessageId("MSG_10_OTP_STALE");
        assertEquals(MsgStatus.FAILED, stale.getStatus());
        assertEquals(ErrorCode.MESSAGE_EXPIRED.getCode(), stale.getErrorCode());
        assertEquals(0, stale.getManualReview());
    }

    @Test
    void shouldAutoRequeueLowPriorityAndEmailStaleAcceptedAndStopAtMaxAttempts() {
        RocketMQTemplate mockMq = okMockMq();
        StuckStatusReaper isolated = newReaper(mockMq, mock(VendorClient.class), mock(TaskCancelChecker.class), true);

        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_10_LOW_STALE")
                .bizId("BIZ_10_LOW_STALE")
                .templateCode("SMS_PROMO")
                .channelType("SMS")
                .priority(2)
                .receiver("13800138001")
                .renderedContent("活动提醒")
                .status(MsgStatus.ACCEPTED)
                .expireTime(LocalDateTime.now().plusHours(2))
                .requeueCount(0)
                .build());
        backdate("MSG_10_LOW_STALE", 10);

        assertEquals(1, isolated.requeueStaleAccepted());

        ArgumentCaptor<MessageDispatchTask> taskCaptor = ArgumentCaptor.forClass(MessageDispatchTask.class);
        verify(mockMq).syncSend(eq(MqTopics.SMS_LOW), taskCaptor.capture());
        assertEquals("MSG_10_LOW_STALE", taskCaptor.getValue().getMessageId());

        MsgRecord afterFirst = msgRecordMapper.selectByMessageId("MSG_10_LOW_STALE");
        assertEquals(MsgStatus.ACCEPTED, afterFirst.getStatus());
        assertEquals(1, afterFirst.getRequeueCount());

        // 达到上限（3 次）仍滞留 10 → 终止重投落 40 (manual_review=0)
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, "MSG_10_LOW_STALE")
                .set(MsgRecord::getRequeueCount, 3)
                .set(MsgRecord::getUpdateTime, LocalDateTime.now().minusMinutes(10)));

        assertEquals(1, isolated.requeueStaleAccepted());
        verify(mockMq).syncSend(eq(MqTopics.SMS_LOW), any(Object.class));
        MsgRecord exhausted = msgRecordMapper.selectByMessageId("MSG_10_LOW_STALE");
        assertEquals(MsgStatus.FAILED, exhausted.getStatus());
        assertEquals(0, exhausted.getManualReview());
    }

    @Test
    void shouldReconcileStaleVendorAcceptedWithPolicyForNotFoundAndMaxAttempts() {
        RocketMQTemplate mockMq = okMockMq();
        VendorClient mockVendor = mock(VendorClient.class);
        StuckStatusReaper isolated = newReaper(mockMq, mockVendor, mock(TaskCancelChecker.class), true);

        insertVendorAccepted("MSG_20_OK", "BIZ_20_OK", "SMS", 1, "VENDOR_A", "VA_20_1", 0);
        insertVendorAccepted("MSG_20_FAIL", "BIZ_20_FAIL", "SMS", 2, "VENDOR_A", "VA_20_2", 0);
        insertVendorAccepted("MSG_20_PEND", "BIZ_20_PEND", "SMS", 2, "VENDOR_A", "VA_20_3", 0);
        insertVendorAccepted("MSG_20_MAX", "BIZ_20_MAX", "SMS", 1, "VENDOR_A", "VA_20_4", 4);
        insertVendorAccepted("MSG_20_MISS_HIGH", "BIZ_20_MISS_HIGH", "SMS", 1, "VENDOR_A", "VA_20_5", 0);
        insertVendorAccepted("MSG_20_MISS_LOW", "BIZ_20_MISS_LOW", "SMS", 2, "VENDOR_A", "VA_20_6", 0);
        insertVendorAccepted("MSG_20_EMAIL", "BIZ_20_EMAIL", "EMAIL", 2, "EMAIL_MOCK", "EM_20_1", 0);

        when(mockVendor.queryDeliveryStatus("VENDOR_A", "MSG_20_OK"))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_20_OK").vendorMsgId("VA_20_1")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_DELIVERED).build());
        when(mockVendor.queryDeliveryStatus("VENDOR_A", "MSG_20_FAIL"))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_20_FAIL").vendorMsgId("VA_20_2")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_FAILED).failReason("空号").build());
        when(mockVendor.queryDeliveryStatus("VENDOR_A", "MSG_20_PEND"))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_20_PEND").vendorMsgId("VA_20_3")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_PENDING).build());
        when(mockVendor.queryDeliveryStatus("VENDOR_A", "MSG_20_MAX"))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_20_MAX").vendorMsgId("VA_20_4")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_PENDING).build());
        when(mockVendor.queryDeliveryStatus("VENDOR_A", "MSG_20_MISS_HIGH"))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_20_MISS_HIGH")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_NOT_FOUND).build());
        when(mockVendor.queryDeliveryStatus("VENDOR_A", "MSG_20_MISS_LOW"))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_20_MISS_LOW")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_NOT_FOUND).build());

        assertEquals(6, isolated.reconcileStaleVendorAccepted());
        verify(mockVendor, never()).queryDeliveryStatus(eq("EMAIL_MOCK"), eq("MSG_20_EMAIL"));

        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId("MSG_20_OK").getStatus());
        assertEquals(MsgStatus.FAILED, msgRecordMapper.selectByMessageId("MSG_20_FAIL").getStatus());

        MsgRecord pending = msgRecordMapper.selectByMessageId("MSG_20_PEND");
        assertEquals(MsgStatus.VENDOR_ACCEPTED, pending.getStatus());
        assertEquals(1, pending.getQueryCount());
        assertNotNull(pending.getNextQueryTime());

        // 达到最大反查次数直接终止落 40 (manual_review=0)
        MsgRecord maxed = msgRecordMapper.selectByMessageId("MSG_20_MAX");
        assertEquals(MsgStatus.FAILED, maxed.getStatus());
        assertEquals(5, maxed.getQueryCount());
        assertNull(maxed.getNextQueryTime());
        assertEquals(0, maxed.getManualReview());

        // 高优 20 NOT_FOUND 直接丢弃落 40
        MsgRecord highMiss = msgRecordMapper.selectByMessageId("MSG_20_MISS_HIGH");
        assertEquals(MsgStatus.FAILED, highMiss.getStatus());
        assertEquals(0, highMiss.getManualReview());

        // 低优 20 NOT_FOUND 自动退回 10 并重投
        MsgRecord lowMiss = msgRecordMapper.selectByMessageId("MSG_20_MISS_LOW");
        assertEquals(MsgStatus.ACCEPTED, lowMiss.getStatus());
        assertEquals(1, lowMiss.getRequeueCount());
        verify(mockMq).syncSend(eq(MqTopics.SMS_LOW), any(MessageDispatchTask.class));
        verify(mockMq, never()).syncSend(eq(MqTopics.SMS_HIGH), any(Object.class));
    }

    @Test
    void shouldHandleExpiredUnknown45ByPriorityAndVendorQueryResult() {
        RocketMQTemplate mockMq = okMockMq();
        VendorClient mockVendor = mock(VendorClient.class);
        StuckStatusReaper isolated = newReaper(mockMq, mockVendor, mock(TaskCancelChecker.class), true);

        // 1. 高优 45 反查已送达 → 修正为 30
        insertUnknown("MSG_45_DELIVERED", "BIZ_45_DELIVERED", "SMS", 1, LocalDateTime.now().minusSeconds(10));
        // 2. 低优 45 反查受理中 → 转回 20
        insertUnknown("MSG_45_PENDING", "BIZ_45_PENDING", "SMS", 2, LocalDateTime.now().plusHours(1));
        // 3. 高优 45 反查 NOT_FOUND → 直接丢弃落 40，绝不重投
        insertUnknown("MSG_45_OTP_MISS", "BIZ_45_OTP_MISS", "SMS", 1, LocalDateTime.now().plusMinutes(5));
        // 4. 低优 45 反查 NOT_FOUND → 自动退回 10 并重投
        insertUnknown("MSG_45_LOW_MISS", "BIZ_45_LOW_MISS", "SMS", 2, LocalDateTime.now().plusHours(1));
        // 5. 低优 45 查单连不上（返回 null）→ 依赖供应商幂等，全自动退回 10 重投
        insertUnknown("MSG_45_LOW_DOWN", "BIZ_45_LOW_DOWN", "SMS", 2, LocalDateTime.now().plusHours(1));

        when(mockVendor.queryDeliveryStatus(any(), eq("MSG_45_DELIVERED")))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_45_DELIVERED").vendorMsgId("VA_45_1")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_DELIVERED).build());
        when(mockVendor.queryDeliveryStatus(any(), eq("MSG_45_PENDING")))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_45_PENDING").vendorMsgId("VA_45_2")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_PENDING).build());
        when(mockVendor.queryDeliveryStatus(any(), eq("MSG_45_OTP_MISS")))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_45_OTP_MISS")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_NOT_FOUND).build());
        when(mockVendor.queryDeliveryStatus(any(), eq("MSG_45_LOW_MISS")))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_45_LOW_MISS")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_NOT_FOUND).build());
        when(mockVendor.queryDeliveryStatus(any(), eq("MSG_45_LOW_DOWN")))
                .thenReturn(null);

        assertEquals(5, isolated.reapExpiredUnknown());

        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId("MSG_45_DELIVERED").getStatus());
        assertEquals(MsgStatus.VENDOR_ACCEPTED, msgRecordMapper.selectByMessageId("MSG_45_PENDING").getStatus());

        MsgRecord highMiss = msgRecordMapper.selectByMessageId("MSG_45_OTP_MISS");
        assertEquals(MsgStatus.FAILED, highMiss.getStatus());
        assertEquals(0, highMiss.getManualReview());

        MsgRecord lowMiss = msgRecordMapper.selectByMessageId("MSG_45_LOW_MISS");
        assertEquals(MsgStatus.ACCEPTED, lowMiss.getStatus());
        assertEquals(1, lowMiss.getRequeueCount());

        MsgRecord lowDown = msgRecordMapper.selectByMessageId("MSG_45_LOW_DOWN");
        assertEquals(MsgStatus.ACCEPTED, lowDown.getStatus());
        assertEquals(1, lowDown.getRequeueCount());

        verify(mockMq, org.mockito.Mockito.times(2)).syncSend(eq(MqTopics.SMS_LOW), any(MessageDispatchTask.class));
        verify(mockMq, never()).syncSend(eq(MqTopics.SMS_HIGH), any(Object.class));
    }

    @Test
    void shouldAutoRetryDueFailed40ForLowSmsAndEmailWhileSkippingCancelledExpiredAndPermanentRejections() {
        RocketMQTemplate mockMq = okMockMq();
        TaskCancelChecker cancelChecker = mock(TaskCancelChecker.class);
        when(cancelChecker.isCancelled("TASK_CANCELLED_99")).thenReturn(true);
        StuckStatusReaper isolated = newReaper(mockMq, mock(VendorClient.class), cancelChecker, true);

        LocalDateTime dueTime = LocalDateTime.now().minusSeconds(10);
        // 1. 到点可重试的低优短信 → 自动退回 10 重投
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_LOW_DUE").bizId("BIZ_40_LOW_DUE").templateCode("SMS_PROMO")
                .channelType("SMS").priority(2).receiver("13800138001").renderedContent("营销通知")
                .status(MsgStatus.FAILED).errorCode(ErrorCode.VENDOR_REJECTED.getCode())
                .failReason("HTTP 500").expireTime(LocalDateTime.now().plusHours(2))
                .requeueCount(0).nextRetryTime(dueTime).build());
        // 2. 到点可重试的邮件 → 自动退回 10 重投
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_EMAIL_DUE").bizId("BIZ_40_EMAIL_DUE").templateCode("EMAIL_BILL")
                .channelType("EMAIL").priority(1).receiver("alice@example.com").renderedContent("电子账单")
                .status(MsgStatus.FAILED).errorCode(ErrorCode.VENDOR_UNREACHABLE.getCode())
                .failReason("SMTP refused").expireTime(LocalDateTime.now().plusHours(2))
                .requeueCount(1).nextRetryTime(dueTime).build());
        // 3. 命中群发撤回标记的低优短信 → 中止重投并改写撤回原因
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_BATCH_CANCEL").bizId("TASK_CANCELLED_99_1").templateCode("SMS_PROMO")
                .channelType("SMS").priority(2).receiver("13800138002").renderedContent("撤回活动")
                .status(MsgStatus.FAILED).errorCode(ErrorCode.VENDOR_REJECTED.getCode())
                .failReason("HTTP 500").expireTime(LocalDateTime.now().plusHours(2))
                .requeueCount(0).nextRetryTime(dueTime).build());
        // 4. 运营商权威拒收（error_code 为空）→ 不得被自动重投扫出
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_CARRIER_REJECT").bizId("BIZ_40_CARRIER").templateCode("SMS_PROMO")
                .channelType("SMS").priority(2).receiver("13800138003").renderedContent("停机号码")
                .status(MsgStatus.FAILED).failReason("号码停机").build());
        // 5. 已过期的 40 记录 → 标过期错误码并清空 nextRetryTime，绝不重投
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_EXPIRED").bizId("BIZ_40_EXPIRED").templateCode("SMS_PROMO")
                .channelType("SMS").priority(2).receiver("13800138004").renderedContent("过期活动")
                .status(MsgStatus.FAILED).errorCode(ErrorCode.VENDOR_REJECTED.getCode())
                .failReason("HTTP 500").expireTime(LocalDateTime.now().minusMinutes(1))
                .requeueCount(0).nextRetryTime(dueTime).build());

        assertEquals(4, isolated.requeueFailedAutoRetryable());

        MsgRecord low = msgRecordMapper.selectByMessageId("MSG_40_LOW_DUE");
        assertEquals(MsgStatus.ACCEPTED, low.getStatus());
        assertEquals(1, low.getRequeueCount());
        assertNull(low.getNextRetryTime());
        assertNull(low.getErrorCode());

        MsgRecord email = msgRecordMapper.selectByMessageId("MSG_40_EMAIL_DUE");
        assertEquals(MsgStatus.ACCEPTED, email.getStatus());
        assertEquals(2, email.getRequeueCount());
        assertNull(email.getNextRetryTime());

        MsgRecord cancelled = msgRecordMapper.selectByMessageId("MSG_40_BATCH_CANCEL");
        assertEquals(MsgStatus.FAILED, cancelled.getStatus());
        assertEquals(BatchDispatchProcessor.TASK_CANCELLED_REASON, cancelled.getFailReason());
        assertNull(cancelled.getNextRetryTime());

        MsgRecord carrierReject = msgRecordMapper.selectByMessageId("MSG_40_CARRIER_REJECT");
        assertEquals(MsgStatus.FAILED, carrierReject.getStatus());
        assertEquals("号码停机", carrierReject.getFailReason());

        MsgRecord expired = msgRecordMapper.selectByMessageId("MSG_40_EXPIRED");
        assertEquals(MsgStatus.FAILED, expired.getStatus());
        assertEquals(ErrorCode.MESSAGE_EXPIRED.getCode(), expired.getErrorCode());
        assertNull(expired.getNextRetryTime());

        verify(mockMq).syncSend(eq(MqTopics.SMS_LOW), any(MessageDispatchTask.class));
        verify(mockMq).syncSend(eq(MqTopics.EMAIL), any(MessageDispatchTask.class));
    }

    private RocketMQTemplate okMockMq() {
        RocketMQTemplate mockMq = mock(RocketMQTemplate.class);
        SendResult ok = new SendResult();
        ok.setSendStatus(SendStatus.SEND_OK);
        when(mockMq.syncSend(anyString(), any(Object.class))).thenReturn(ok);
        return mockMq;
    }

    private StuckStatusReaper newReaper(RocketMQTemplate mq,
                                        VendorClient vendorClient,
                                        TaskCancelChecker cancelChecker,
                                        boolean queryEnabled) {
        StatusReaperProperties props = new StatusReaperProperties();
        props.setVendorQueryEnabled(queryEnabled);
        return new StuckStatusReaper(msgRecordMapper, props, mq, templateCacheService,
                vendorClient, callbackService, cancelChecker);
    }

    private void insert(String messageId, String bizId, String channelType, int priority, int status) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType(channelType)
                .priority(priority)
                .receiver("13800138000")
                .renderedContent("验证码 123456")
                .status(status)
                .build());
    }

    private void insertVendorAccepted(String messageId, String bizId, String channelType, int priority,
                                      String vendorCode, String vendorMsgId, int queryCount) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType(channelType)
                .priority(priority)
                .receiver("13800138000")
                .renderedContent("测试文案")
                .vendorCode(vendorCode)
                .vendorMsgId(vendorMsgId)
                .status(MsgStatus.VENDOR_ACCEPTED)
                .queryCount(queryCount)
                .expireTime(LocalDateTime.now().plusHours(1))
                .build());
        backdate(messageId, 10);
    }

    private void insertUnknown(String messageId, String bizId, String channelType,
                               int priority, LocalDateTime expireTime) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType(channelType)
                .priority(priority)
                .receiver("13800138000")
                .renderedContent("超时消息")
                .status(MsgStatus.UNKNOWN)
                .failReason("调用超时")
                .expireTime(expireTime)
                .build());
        backdate(messageId, 10);
    }

    private void backdate(String messageId, int minutes) {
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .set(MsgRecord::getUpdateTime, LocalDateTime.now().minusMinutes(minutes)));
        assertNotNull(msgRecordMapper.selectByMessageId(messageId));
    }
}
