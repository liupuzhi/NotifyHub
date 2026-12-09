package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.client.VendorClient;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.dto.VendorDeliveryQueryResp;
import com.notifyhub.core.model.entity.MsgRecord;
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
    void shouldMarkStaleSendingAsUnknown() {
        insert("MSG_STUCK_15", "BIZ_STUCK_15", MsgStatus.SENDING);
        backdate("MSG_STUCK_15", 10);

        int marked = reaper.markStaleSendingAsUnknown();

        assertEquals(1, marked);
        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_STUCK_15");
        assertEquals(MsgStatus.UNKNOWN, record.getStatus());
        assertEquals("抢占发送权后未完成外发，结果未知，待人工核对", record.getFailReason());
        assertEquals(1, record.getManualReview());
    }

    @Test
    void shouldKeepFreshSendingUntouched() {
        insert("MSG_FRESH_15", "BIZ_FRESH_15", MsgStatus.SENDING);

        int marked = reaper.markStaleSendingAsUnknown();

        assertEquals(0, marked);
        assertEquals(MsgStatus.SENDING,
                msgRecordMapper.selectByMessageId("MSG_FRESH_15").getStatus());
    }

    @Test
    void shouldReapExpiredUnknownToFailed() {
        insert("MSG_STUCK_45", "BIZ_STUCK_45", MsgStatus.UNKNOWN);
        backdate("MSG_STUCK_45", 10);

        int reaped = reaper.reapExpiredUnknown();

        assertEquals(1, reaped);
        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_STUCK_45");
        assertEquals(MsgStatus.FAILED, record.getStatus());
        assertEquals("超时未收到供应商回执，结果无法确认", record.getFailReason());
    }

    @Test
    void shouldKeepManualReviewFlagWhenStaleSendingReapedToFailed() {
        insert("MSG_STUCK_LATE", "BIZ_STUCK_LATE", MsgStatus.SENDING);
        backdate("MSG_STUCK_LATE", 10);
        assertEquals(1, reaper.markStaleSendingAsUnknown());

        backdate("MSG_STUCK_LATE", 10);
        assertEquals(1, reaper.reapExpiredUnknown());

        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_STUCK_LATE");
        assertEquals(MsgStatus.FAILED, record.getStatus());
        assertEquals(1, record.getManualReview());
    }

    @Test
    void shouldNotTouchOtherStatuses() {
        insert("MSG_DONE_30", "BIZ_DONE_30", MsgStatus.DELIVERED);
        backdate("MSG_DONE_30", 10);

        assertEquals(0, reaper.markStaleSendingAsUnknown());
        assertEquals(0, reaper.reapExpiredUnknown());
        assertEquals(MsgStatus.DELIVERED,
                msgRecordMapper.selectByMessageId("MSG_DONE_30").getStatus());
    }

    @Test
    void shouldExpireOverdueAcceptedOtpWithoutRequeueingToMq() {
        RocketMQTemplate mockMq = mock(RocketMQTemplate.class);
        StuckStatusReaper isolated = newReaper(mockMq, mock(VendorClient.class), true);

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

        int expiredCount = isolated.reapExpiredAccepted();
        int requeuedCount = isolated.requeueStaleAccepted();

        assertEquals(1, expiredCount);
        assertEquals(0, requeuedCount);
        verify(mockMq, never()).syncSend(anyString(), any(Object.class));

        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_10_OTP_EXP");
        assertEquals(MsgStatus.FAILED, record.getStatus());
        assertEquals(ErrorCode.MESSAGE_EXPIRED.getCode(), record.getErrorCode());
        assertEquals(0, record.getManualReview(), "过期验证码直接作废，无需人工补发");
    }

    @Test
    void shouldRequeueUnexpiredStaleAcceptedViaPlainSyncSendAndStopAtMaxAttempts() {
        RocketMQTemplate mockMq = mock(RocketMQTemplate.class);
        SendResult ok = new SendResult();
        ok.setSendStatus(SendStatus.SEND_OK);
        when(mockMq.syncSend(anyString(), any(Object.class))).thenReturn(ok);

        StuckStatusReaper isolated = newReaper(mockMq, mock(VendorClient.class), true);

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
        assertEquals("SMS", taskCaptor.getValue().getChannelType());
        assertEquals(2, taskCaptor.getValue().getPriority());

        MsgRecord afterFirst = msgRecordMapper.selectByMessageId("MSG_10_LOW_STALE");
        assertEquals(MsgStatus.ACCEPTED, afterFirst.getStatus());
        assertEquals(1, afterFirst.getRequeueCount());

        // 达到上限（3 次）仍滞留 10 → 不再补投，转 40 + manual_review=1
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, "MSG_10_LOW_STALE")
                .set(MsgRecord::getRequeueCount, 3)
                .set(MsgRecord::getUpdateTime, LocalDateTime.now().minusMinutes(10)));

        assertEquals(1, isolated.requeueStaleAccepted());
        verify(mockMq).syncSend(eq(MqTopics.SMS_LOW), any(Object.class)); // 仍仅调用过 1 次
        MsgRecord exhausted = msgRecordMapper.selectByMessageId("MSG_10_LOW_STALE");
        assertEquals(MsgStatus.FAILED, exhausted.getStatus());
        assertEquals(1, exhausted.getManualReview());
    }

    @Test
    void shouldReconcileStaleVendorAcceptedAcrossDeliveredFailedPendingAndNotFound() {
        VendorClient mockVendor = mock(VendorClient.class);
        StuckStatusReaper isolated = newReaper(mock(RocketMQTemplate.class), mockVendor, true);

        // 1. 20 → 30 (DELIVERED)
        insertVendorAccepted("MSG_20_OK", "BIZ_20_OK", "SMS", "VENDOR_A", "VA_20_1", 0);
        // 2. 20 → 40 (FAILED)
        insertVendorAccepted("MSG_20_FAIL", "BIZ_20_FAIL", "SMS", "VENDOR_A", "VA_20_2", 0);
        // 3. 20 → PENDING（未达上限：阶梯退避）
        insertVendorAccepted("MSG_20_PEND", "BIZ_20_PEND", "SMS", "VENDOR_A", "VA_20_3", 0);
        // 4. 20 → PENDING 达上限（第 5 次）：标人工核对
        insertVendorAccepted("MSG_20_MAX", "BIZ_20_MAX", "SMS", "VENDOR_A", "VA_20_4", 4);
        // 5. 20 → NOT_FOUND：异常告警标人工核对
        insertVendorAccepted("MSG_20_MISS", "BIZ_20_MISS", "SMS", "VENDOR_A", "VA_20_5", 0);
        // 6. 历史 EMAIL 记录不得发起短信查单
        insertVendorAccepted("MSG_20_EMAIL", "BIZ_20_EMAIL", "EMAIL", "EMAIL_MOCK", "EM_20_1", 0);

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
        when(mockVendor.queryDeliveryStatus("VENDOR_A", "MSG_20_MISS"))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_20_MISS")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_NOT_FOUND).build());

        int handled = isolated.reconcileStaleVendorAccepted();
        assertEquals(5, handled);
        verify(mockVendor, never()).queryDeliveryStatus(eq("EMAIL_MOCK"), eq("MSG_20_EMAIL"));

        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId("MSG_20_OK").getStatus());

        MsgRecord failed = msgRecordMapper.selectByMessageId("MSG_20_FAIL");
        assertEquals(MsgStatus.FAILED, failed.getStatus());
        assertEquals("空号", failed.getFailReason());

        MsgRecord pending = msgRecordMapper.selectByMessageId("MSG_20_PEND");
        assertEquals(MsgStatus.VENDOR_ACCEPTED, pending.getStatus());
        assertEquals(1, pending.getQueryCount());
        assertNotNull(pending.getNextQueryTime());
        assertEquals(0, pending.getManualReview());

        MsgRecord maxed = msgRecordMapper.selectByMessageId("MSG_20_MAX");
        assertEquals(MsgStatus.VENDOR_ACCEPTED, maxed.getStatus());
        assertEquals(5, maxed.getQueryCount());
        assertNull(maxed.getNextQueryTime());
        assertEquals(1, maxed.getManualReview());

        MsgRecord missing = msgRecordMapper.selectByMessageId("MSG_20_MISS");
        assertEquals(MsgStatus.VENDOR_ACCEPTED, missing.getStatus());
        assertEquals(1, missing.getManualReview());
    }

    @Test
    void shouldActiveQueryBeforeReapingExpiredUnknown45() {
        RocketMQTemplate mockMq = mock(RocketMQTemplate.class);
        SendResult ok = new SendResult();
        ok.setSendStatus(SendStatus.SEND_OK);
        when(mockMq.syncSend(anyString(), any(Object.class))).thenReturn(ok);

        VendorClient mockVendor = mock(VendorClient.class);
        StuckStatusReaper isolated = newReaper(mockMq, mockVendor, true);

        // 1. 45 反查已送达 → 修正为 30，避免误判失败引发重复补发
        insertUnknown("MSG_45_DELIVERED", "BIZ_45_DELIVERED", 1, LocalDateTime.now().minusSeconds(10));
        // 2. 45 反查受理中 → 转回 20 持续跟踪并补填外部流水号
        insertUnknown("MSG_45_PENDING", "BIZ_45_PENDING", 2, LocalDateTime.now().plusHours(1));
        // 3. 45 反查 NOT_FOUND + 验证码已过期 → 直接落 40 (MESSAGE_EXPIRED)，绝不重发
        insertUnknown("MSG_45_OTP_MISS", "BIZ_45_OTP_MISS", 1, LocalDateTime.now().minusSeconds(30));
        // 4. 45 反查 NOT_FOUND + 低优通知未过期 → 安全退回 10 并补偿重投
        insertUnknown("MSG_45_LOW_MISS", "BIZ_45_LOW_MISS", 2, LocalDateTime.now().plusHours(1));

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

        assertEquals(4, isolated.reapExpiredUnknown());

        MsgRecord delivered = msgRecordMapper.selectByMessageId("MSG_45_DELIVERED");
        assertEquals(MsgStatus.DELIVERED, delivered.getStatus());
        assertEquals("VA_45_1", delivered.getVendorMsgId());
        assertEquals(0, delivered.getManualReview());
        assertNull(delivered.getFailReason());

        MsgRecord pending = msgRecordMapper.selectByMessageId("MSG_45_PENDING");
        assertEquals(MsgStatus.VENDOR_ACCEPTED, pending.getStatus());
        assertEquals("VA_45_2", pending.getVendorMsgId());
        assertEquals(0, pending.getManualReview());
        assertNotNull(pending.getNextQueryTime());

        MsgRecord expiredOtp = msgRecordMapper.selectByMessageId("MSG_45_OTP_MISS");
        assertEquals(MsgStatus.FAILED, expiredOtp.getStatus());
        assertEquals(ErrorCode.MESSAGE_EXPIRED.getCode(), expiredOtp.getErrorCode());
        assertEquals(0, expiredOtp.getManualReview());

        MsgRecord requeuedLow = msgRecordMapper.selectByMessageId("MSG_45_LOW_MISS");
        assertEquals(MsgStatus.ACCEPTED, requeuedLow.getStatus());
        assertEquals(1, requeuedLow.getRequeueCount());
        verify(mockMq).syncSend(eq(MqTopics.SMS_LOW), any(MessageDispatchTask.class));
        verify(mockMq, never()).syncSend(eq(MqTopics.SMS_HIGH), any(Object.class));
    }

    private StuckStatusReaper newReaper(RocketMQTemplate mq, VendorClient vendorClient, boolean queryEnabled) {
        StatusReaperProperties props = new StatusReaperProperties();
        props.setVendorQueryEnabled(queryEnabled);
        return new StuckStatusReaper(msgRecordMapper, props, mq, templateCacheService, vendorClient, callbackService);
    }

    private void insert(String messageId, String bizId, int status) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("验证码 123456")
                .status(status)
                .build());
    }

    private void insertVendorAccepted(String messageId, String bizId, String channelType,
                                      String vendorCode, String vendorMsgId, int queryCount) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType(channelType)
                .priority(1)
                .receiver("13800138000")
                .renderedContent("测试文案")
                .vendorCode(vendorCode)
                .vendorMsgId(vendorMsgId)
                .status(MsgStatus.VENDOR_ACCEPTED)
                .queryCount(queryCount)
                .build());
        backdate(messageId, 10);
    }

    private void insertUnknown(String messageId, String bizId, int priority, LocalDateTime expireTime) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(priority)
                .receiver("13800138000")
                .renderedContent("超时消息")
                .status(MsgStatus.UNKNOWN)
                .failReason("调用超时")
                .manualReview(1)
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
