package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.batch.TaskCancelChecker;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LocalStatusReaperTest {

    @Autowired
    private LocalStatusReaper localStatusReaper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private TemplateCacheService templateCacheService;

    @Test
    void shouldDropExpiredAcceptedWith4012AndUnexpiredStaleHighPriorityWith5000() {
        RocketMQTemplate mockMq = okMockMq();
        LocalStatusReaper isolated = newLocalReaper(mockMq, mock(TaskCancelChecker.class));

        // 1. 已过期的验证码 -> 40 + 4012 MESSAGE_EXPIRED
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
        // 2. 未过期但滞留超时的高优短信 -> 40 + 5000 SYSTEM_ERROR（不再误标为 4012 过期）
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

        MsgRecord stale = msgRecordMapper.selectByMessageId("MSG_10_OTP_STALE");
        assertEquals(MsgStatus.FAILED, stale.getStatus());
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), stale.getErrorCode());
        assertEquals(CompensationPolicy.HIGH_PRIORITY_STALE_DROP_REASON, stale.getFailReason());
    }

    @Test
    void shouldAutoRequeueLowPriorityStaleAcceptedAndStopAtMaxAutoRequeueCount() {
        RocketMQTemplate mockMq = okMockMq();
        LocalStatusReaper isolated = newLocalReaper(mockMq, mock(TaskCancelChecker.class));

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

        // 达到上限（3 次）仍滞留 10 → 终止重投落 40 (5000)
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, "MSG_10_LOW_STALE")
                .set(MsgRecord::getRequeueCount, 3)
                .set(MsgRecord::getUpdateTime, LocalDateTime.now().minusMinutes(10)));

        assertEquals(1, isolated.requeueStaleAccepted());
        verify(mockMq, times(1)).syncSend(eq(MqTopics.SMS_LOW), any(Object.class));
        MsgRecord exhausted = msgRecordMapper.selectByMessageId("MSG_10_LOW_STALE");
        assertEquals(MsgStatus.FAILED, exhausted.getStatus());
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), exhausted.getErrorCode());
        assertEquals(CompensationPolicy.AUTO_RETRY_EXHAUSTED_REASON, exhausted.getFailReason());
    }

    @Test
    void shouldTransitionStaleSmsSendingTo45WithImmediateNextQueryTime() {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_STUCK_15")
                .bizId("BIZ_STUCK_15")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("验证码 123456")
                .status(MsgStatus.SENDING)
                .build());
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_FRESH_15")
                .bizId("BIZ_FRESH_15")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("新鲜在途短信")
                .status(MsgStatus.SENDING)
                .build());
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_DONE_30")
                .bizId("BIZ_DONE_30")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("已送达")
                .status(MsgStatus.DELIVERED)
                .build());
        backdate("MSG_STUCK_15", 10);
        backdate("MSG_DONE_30", 10);

        assertEquals(1, localStatusReaper.handleStaleSending());

        MsgRecord unknown = msgRecordMapper.selectByMessageId("MSG_STUCK_15");
        assertEquals(MsgStatus.UNKNOWN, unknown.getStatus());
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), unknown.getErrorCode());
        assertEquals(0, unknown.getQueryCount());
        assertNotNull(unknown.getNextQueryTime(), "15 超时转 45 应立即排入 next_query_time 供对账线程首查");

        assertEquals(MsgStatus.SENDING, msgRecordMapper.selectByMessageId("MSG_FRESH_15").getStatus());
        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId("MSG_DONE_30").getStatus());
    }

    @Test
    void shouldHandleStaleEmailSendingWithFullGuardrailsIncludingBatchCancelAndExpiry() {
        RocketMQTemplate mockMq = okMockMq();
        TaskCancelChecker cancelChecker = mock(TaskCancelChecker.class);
        when(cancelChecker.isCancelled("TASK_EMAIL_CANCEL")).thenReturn(true);
        LocalStatusReaper isolated = newLocalReaper(mockMq, cancelChecker);

        // 1. 正常邮件 15 卡死 -> 直接退回 10 重投
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_EMAIL_15_OK")
                .bizId("BIZ_EMAIL_15_OK")
                .templateCode("EMAIL_NOTICE")
                .channelType("EMAIL")
                .priority(2)
                .receiver("alice@example.com")
                .renderedContent("账单邮件")
                .status(MsgStatus.SENDING)
                .expireTime(LocalDateTime.now().plusHours(2))
                .build());
        // 2. 命中撤回标记的邮件 15 -> 统一护栏拦截，中止补投落 40
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_EMAIL_15_CANCEL")
                .bizId("TASK_EMAIL_CANCEL_1")
                .templateCode("EMAIL_NOTICE")
                .channelType("EMAIL")
                .priority(2)
                .receiver("bob@example.com")
                .renderedContent("撤回邮件")
                .status(MsgStatus.SENDING)
                .expireTime(LocalDateTime.now().plusHours(2))
                .build());
        // 3. 已过期的邮件 15 -> 落 40 + 4012
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_EMAIL_15_EXP")
                .bizId("BIZ_EMAIL_15_EXP")
                .templateCode("EMAIL_NOTICE")
                .channelType("EMAIL")
                .priority(2)
                .receiver("carol@example.com")
                .renderedContent("过期邮件")
                .status(MsgStatus.SENDING)
                .expireTime(LocalDateTime.now().minusMinutes(1))
                .build());
        backdate("MSG_EMAIL_15_OK", 10);
        backdate("MSG_EMAIL_15_CANCEL", 10);
        backdate("MSG_EMAIL_15_EXP", 10);

        assertEquals(3, isolated.handleStaleSending());

        verify(mockMq, times(1)).syncSend(eq(MqTopics.EMAIL), any(MessageDispatchTask.class));

        MsgRecord ok = msgRecordMapper.selectByMessageId("MSG_EMAIL_15_OK");
        assertEquals(MsgStatus.ACCEPTED, ok.getStatus());
        assertEquals(1, ok.getRequeueCount());

        MsgRecord cancelled = msgRecordMapper.selectByMessageId("MSG_EMAIL_15_CANCEL");
        assertEquals(MsgStatus.FAILED, cancelled.getStatus());
        assertEquals(BatchDispatchProcessor.TASK_CANCELLED_REASON, cancelled.getFailReason());
        assertNull(cancelled.getErrorCode());

        MsgRecord exp = msgRecordMapper.selectByMessageId("MSG_EMAIL_15_EXP");
        assertEquals(MsgStatus.FAILED, exp.getStatus());
        assertEquals(ErrorCode.MESSAGE_EXPIRED.getCode(), exp.getErrorCode());
    }

    @Test
    void shouldFallbackRequeueEmailStuckIn45() {
        RocketMQTemplate mockMq = okMockMq();
        LocalStatusReaper isolated = newLocalReaper(mockMq, mock(TaskCancelChecker.class));

        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_EMAIL_45")
                .bizId("BIZ_EMAIL_45")
                .templateCode("EMAIL_NOTICE")
                .channelType("EMAIL")
                .priority(2)
                .receiver("alice@example.com")
                .renderedContent("异常落45的邮件")
                .status(MsgStatus.UNKNOWN)
                .errorCode(ErrorCode.VENDOR_TIMEOUT.getCode())
                .failReason("SMTP超时")
                .expireTime(LocalDateTime.now().plusHours(2))
                .nextQueryTime(LocalDateTime.now().minusSeconds(10))
                .build());

        assertEquals(1, isolated.requeueEmailUnknown());

        verify(mockMq, times(1)).syncSend(eq(MqTopics.EMAIL), any(MessageDispatchTask.class));
        MsgRecord requeued = msgRecordMapper.selectByMessageId("MSG_EMAIL_45");
        assertEquals(MsgStatus.ACCEPTED, requeued.getStatus());
        assertEquals(1, requeued.getRequeueCount());
        assertNull(requeued.getErrorCode());
        assertNull(requeued.getFailReason());
        assertNull(requeued.getNextQueryTime());
    }

    @Test
    void shouldAutoRetryDueFailed40WhileSkippingCancelledExpiredHighPriorityAndPermanentRejections() {
        RocketMQTemplate mockMq = okMockMq();
        TaskCancelChecker cancelChecker = mock(TaskCancelChecker.class);
        when(cancelChecker.isCancelled("TASK_CANCELLED_99")).thenReturn(true);
        LocalStatusReaper isolated = newLocalReaper(mockMq, cancelChecker);

        LocalDateTime dueTime = LocalDateTime.now().minusSeconds(10);
        // 1. 到点可重试的低优短信 -> 自动退回 10 重投
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_LOW_DUE").bizId("BIZ_40_LOW_DUE").templateCode("SMS_PROMO")
                .channelType("SMS").priority(2).receiver("13800138001").renderedContent("营销通知")
                .status(MsgStatus.FAILED).errorCode(ErrorCode.VENDOR_REJECTED.getCode())
                .failReason("HTTP 500").expireTime(LocalDateTime.now().plusHours(2))
                .requeueCount(0).nextRetryTime(dueTime).build());
        // 2. 到点可重试的邮件 -> 自动退回 10 重投
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_EMAIL_DUE").bizId("BIZ_40_EMAIL_DUE").templateCode("EMAIL_BILL")
                .channelType("EMAIL").priority(1).receiver("alice@example.com").renderedContent("电子账单")
                .status(MsgStatus.FAILED).errorCode(ErrorCode.VENDOR_UNREACHABLE.getCode())
                .failReason("SMTP refused").expireTime(LocalDateTime.now().plusHours(2))
                .requeueCount(1).nextRetryTime(dueTime).build());
        // 3. 命中群发撤回标记的低优短信 -> 中止重投并改写撤回原因
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_BATCH_CANCEL").bizId("TASK_CANCELLED_99_1").templateCode("SMS_PROMO")
                .channelType("SMS").priority(2).receiver("13800138002").renderedContent("撤回活动")
                .status(MsgStatus.FAILED).errorCode(ErrorCode.VENDOR_REJECTED.getCode())
                .failReason("HTTP 500").expireTime(LocalDateTime.now().plusHours(2))
                .requeueCount(0).nextRetryTime(dueTime).build());
        // 4. 运营商权威拒收（error_code 为空）-> 不得被扫出
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_CARRIER_REJECT").bizId("BIZ_40_CARRIER").templateCode("SMS_PROMO")
                .channelType("SMS").priority(2).receiver("13800138003").renderedContent("停机号码")
                .status(MsgStatus.FAILED).failReason("号码停机").build());
        // 5. 5003 保守终止记录 -> 即使误带 nextRetryTime 也不得进入 40 自动重试
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_TIMEOUT_5003").bizId("BIZ_40_TIMEOUT_5003").templateCode("SMS_PROMO")
                .channelType("SMS").priority(2).receiver("13800138005").renderedContent("对账超时终止")
                .status(MsgStatus.FAILED).errorCode(ErrorCode.VENDOR_TIMEOUT.getCode())
                .failReason("查单超限").nextRetryTime(dueTime).build());
        // 6. 已过期的 40 记录 -> 标过期错误码并清空 nextRetryTime，绝不重投
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_EXPIRED").bizId("BIZ_40_EXPIRED").templateCode("SMS_PROMO")
                .channelType("SMS").priority(2).receiver("13800138004").renderedContent("过期活动")
                .status(MsgStatus.FAILED).errorCode(ErrorCode.VENDOR_REJECTED.getCode())
                .failReason("HTTP 500").expireTime(LocalDateTime.now().minusMinutes(1))
                .requeueCount(0).nextRetryTime(dueTime).build());
        // 7. 防御性检查：误带 nextRetryTime 的高优短信只清调度时间、保留原错因，绝不重投
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_40_HIGH_DEFENSIVE").bizId("BIZ_40_HIGH_DEF").templateCode("SMS_LOGIN_OTP")
                .channelType("SMS").priority(1).receiver("13800138006").renderedContent("验证码")
                .status(MsgStatus.FAILED).errorCode(ErrorCode.VENDOR_REJECTED.getCode())
                .failReason("HTTP 500").expireTime(LocalDateTime.now().plusHours(1))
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

        MsgRecord timeout5003 = msgRecordMapper.selectByMessageId("MSG_40_TIMEOUT_5003");
        assertEquals(MsgStatus.FAILED, timeout5003.getStatus());
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), timeout5003.getErrorCode());

        MsgRecord expired = msgRecordMapper.selectByMessageId("MSG_40_EXPIRED");
        assertEquals(MsgStatus.FAILED, expired.getStatus());
        assertEquals(ErrorCode.MESSAGE_EXPIRED.getCode(), expired.getErrorCode());
        assertNull(expired.getNextRetryTime());

        MsgRecord highDef = msgRecordMapper.selectByMessageId("MSG_40_HIGH_DEFENSIVE");
        assertEquals(MsgStatus.FAILED, highDef.getStatus());
        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), highDef.getErrorCode());
        assertNull(highDef.getNextRetryTime());

        verify(mockMq).syncSend(eq(MqTopics.SMS_LOW), any(MessageDispatchTask.class));
        verify(mockMq).syncSend(eq(MqTopics.EMAIL), any(MessageDispatchTask.class));
        verify(mockMq, never()).syncSend(eq(MqTopics.SMS_HIGH), any(Object.class));
    }

    private RocketMQTemplate okMockMq() {
        RocketMQTemplate mockMq = mock(RocketMQTemplate.class);
        SendResult ok = new SendResult();
        ok.setSendStatus(SendStatus.SEND_OK);
        when(mockMq.syncSend(anyString(), any(Object.class))).thenReturn(ok);
        return mockMq;
    }

    private LocalStatusReaper newLocalReaper(RocketMQTemplate mq, TaskCancelChecker cancelChecker) {
        StatusReaperProperties props = new StatusReaperProperties();
        CompensationPolicy policy = new CompensationPolicy(
                msgRecordMapper, props, mq, templateCacheService, cancelChecker);
        return new LocalStatusReaper(msgRecordMapper, props, policy);
    }

    private void backdate(String messageId, int minutes) {
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .set(MsgRecord::getUpdateTime, LocalDateTime.now().minusMinutes(minutes)));
        assertNotNull(msgRecordMapper.selectByMessageId(messageId));
    }
}
