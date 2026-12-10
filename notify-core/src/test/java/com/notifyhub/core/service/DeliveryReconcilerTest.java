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
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MqTopics;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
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
class DeliveryReconcilerTest {

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private TemplateCacheService templateCacheService;

    @Autowired
    private CallbackService callbackService;

    @Test
    void shouldReconcile20WithCleanResetOnNotFoundAnd5003OnExhaustion() {
        RocketMQTemplate mockMq = okMockMq();
        VendorClient mockVendor = mock(VendorClient.class);
        DeliveryReconciler reconciler = newReconciler(mockMq, mockVendor, templateCacheService,
                mock(TaskCancelChecker.class), true, 5);

        insertVendorAccepted("MSG_20_OK", "BIZ_20_OK", "SMS", 1, "VENDOR_A", "VA_20_1", 0, 0);
        insertVendorAccepted("MSG_20_FAIL", "BIZ_20_FAIL", "SMS", 2, "VENDOR_A", "VA_20_2", 0, 0);
        insertVendorAccepted("MSG_20_PEND", "BIZ_20_PEND", "SMS", 2, "VENDOR_A", "VA_20_3", 0, 0);
        insertVendorAccepted("MSG_20_MAX", "BIZ_20_MAX", "SMS", 1, "VENDOR_A", "VA_20_4", 4, 0);
        insertVendorAccepted("MSG_20_MISS_HIGH", "BIZ_20_MISS_HIGH", "SMS", 1, "VENDOR_A", "VA_20_5", 0, 0);
        // 低优 20 曾查过 2 次后返回 NOT_FOUND：退回 10 时必须清空 query_count、vendor_code、vendor_msg_id
        insertVendorAccepted("MSG_20_MISS_LOW", "BIZ_20_MISS_LOW", "SMS", 2, "VENDOR_A", "VA_20_6", 2, 0);
        // 低优 20 NOT_FOUND 但已达补投上限 -> 落 40 (5000 + AUTO_RETRY_EXHAUSTED_REASON)
        insertVendorAccepted("MSG_20_MISS_LOW_EXH", "BIZ_20_MISS_LOW_EXH", "SMS", 2, "VENDOR_A", "VA_20_7", 0, 3);
        insertVendorAccepted("MSG_20_EMAIL", "BIZ_20_EMAIL", "EMAIL", 2, "EMAIL_MOCK", "EM_20_1", 0, 0);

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
        when(mockVendor.queryDeliveryStatus("VENDOR_A", "MSG_20_MISS_LOW_EXH"))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_20_MISS_LOW_EXH")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_NOT_FOUND).build());

        assertEquals(7, reconciler.reconcileVendorAccepted());
        verify(mockVendor, never()).queryDeliveryStatus(eq("EMAIL_MOCK"), eq("MSG_20_EMAIL"));

        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId("MSG_20_OK").getStatus());
        assertEquals(MsgStatus.FAILED, msgRecordMapper.selectByMessageId("MSG_20_FAIL").getStatus());

        MsgRecord pending = msgRecordMapper.selectByMessageId("MSG_20_PEND");
        assertEquals(MsgStatus.VENDOR_ACCEPTED, pending.getStatus());
        assertEquals(1, pending.getQueryCount());
        assertNotNull(pending.getNextQueryTime());

        MsgRecord maxed = msgRecordMapper.selectByMessageId("MSG_20_MAX");
        assertEquals(MsgStatus.FAILED, maxed.getStatus());
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), maxed.getErrorCode());
        assertEquals(5, maxed.getQueryCount());
        assertNull(maxed.getNextQueryTime());

        MsgRecord highMiss = msgRecordMapper.selectByMessageId("MSG_20_MISS_HIGH");
        assertEquals(MsgStatus.FAILED, highMiss.getStatus());
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), highMiss.getErrorCode());
        assertEquals(CompensationPolicy.VENDOR_RECORD_NOT_FOUND_REASON, highMiss.getFailReason());

        MsgRecord lowMiss = msgRecordMapper.selectByMessageId("MSG_20_MISS_LOW");
        assertEquals(MsgStatus.ACCEPTED, lowMiss.getStatus());
        assertEquals(1, lowMiss.getRequeueCount());
        assertEquals(0, lowMiss.getQueryCount(), "退回 10 后必须重置 query_count");
        assertNull(lowMiss.getVendorCode(), "退回 10 后必须清空旧 vendor_code");
        assertNull(lowMiss.getVendorMsgId(), "退回 10 后必须清空旧 vendor_msg_id");
        assertNull(lowMiss.getNextQueryTime());

        MsgRecord lowExh = msgRecordMapper.selectByMessageId("MSG_20_MISS_LOW_EXH");
        assertEquals(MsgStatus.FAILED, lowExh.getStatus());
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), lowExh.getErrorCode());
        assertEquals(CompensationPolicy.AUTO_RETRY_EXHAUSTED_REASON, lowExh.getFailReason());

        verify(mockMq, times(1)).syncSend(eq(MqTopics.SMS_LOW), any(MessageDispatchTask.class));
        verify(mockMq, never()).syncSend(eq(MqTopics.SMS_HIGH), any(Object.class));
    }

    @Test
    void shouldBackoff45OnQueryNullAndConservativelyFailAtMaxAttemptsWithoutRequeue() {
        RocketMQTemplate mockMq = okMockMq();
        VendorClient mockVendor = mock(VendorClient.class);
        DeliveryReconciler reconciler = newReconciler(mockMq, mockVendor, templateCacheService,
                mock(TaskCancelChecker.class), true, 10);

        // 1. 高优 45 反查已送达 -> 修正为 30
        insertUnknown("MSG_45_DELIVERED", "BIZ_45_DELIVERED", "SMS", 1, 0, LocalDateTime.now().minusSeconds(10));
        // 2. 低优 45 反查受理中 -> 晋升 20 且 query_count 递增为 1
        insertUnknown("MSG_45_PENDING", "BIZ_45_PENDING", "SMS", 2, 0, LocalDateTime.now().plusHours(1));
        // 3. 高优 45 反查 NOT_FOUND -> 直接丢弃落 40 (5000)，绝不重投
        insertUnknown("MSG_45_OTP_MISS", "BIZ_45_OTP_MISS", "SMS", 1, 0, LocalDateTime.now().plusMinutes(5));
        // 4. 低优 45 反查 NOT_FOUND -> 明确查无记录，退回 10 重投
        insertUnknown("MSG_45_LOW_MISS", "BIZ_45_LOW_MISS", "SMS", 2, 0, LocalDateTime.now().plusHours(1));
        // 5. 高优 45 首次查单网络失败 (null) -> 不立刻判死，保持 45 并按退避重查
        insertUnknown("MSG_45_HIGH_NULL_FIRST", "BIZ_45_HIGH_NULL_FIRST", "SMS", 1, 0, LocalDateTime.now().plusMinutes(5));
        // 6. 低优 45 首次查单网络失败 (null) -> 不盲目重发，保持 45 并按退避重查
        insertUnknown("MSG_45_LOW_NULL_FIRST", "BIZ_45_LOW_NULL_FIRST", "SMS", 2, 0, LocalDateTime.now().plusHours(1));
        // 7. 低优 45 第 5 次查单仍失败 (null) -> 保守落 40 (5003)，绝不盲目重投
        insertUnknown("MSG_45_LOW_NULL_MAX", "BIZ_45_LOW_NULL_MAX", "SMS", 2, 4, LocalDateTime.now().plusHours(1));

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
        when(mockVendor.queryDeliveryStatus(any(), eq("MSG_45_HIGH_NULL_FIRST"))).thenReturn(null);
        when(mockVendor.queryDeliveryStatus(any(), eq("MSG_45_LOW_NULL_FIRST"))).thenReturn(null);
        when(mockVendor.queryDeliveryStatus(any(), eq("MSG_45_LOW_NULL_MAX"))).thenReturn(null);

        assertEquals(7, reconciler.reconcileUnknown());

        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId("MSG_45_DELIVERED").getStatus());

        MsgRecord promoted = msgRecordMapper.selectByMessageId("MSG_45_PENDING");
        assertEquals(MsgStatus.VENDOR_ACCEPTED, promoted.getStatus());
        assertEquals("VA_45_2", promoted.getVendorMsgId());
        assertEquals(1, promoted.getQueryCount(), "45 晋升 20 应同步计入本次查单次数");
        assertNotNull(promoted.getNextQueryTime());
        assertNull(promoted.getErrorCode());

        MsgRecord highMiss = msgRecordMapper.selectByMessageId("MSG_45_OTP_MISS");
        assertEquals(MsgStatus.FAILED, highMiss.getStatus());
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), highMiss.getErrorCode());

        MsgRecord lowMiss = msgRecordMapper.selectByMessageId("MSG_45_LOW_MISS");
        assertEquals(MsgStatus.ACCEPTED, lowMiss.getStatus());
        assertEquals(1, lowMiss.getRequeueCount());
        assertEquals(0, lowMiss.getQueryCount());

        MsgRecord highNullFirst = msgRecordMapper.selectByMessageId("MSG_45_HIGH_NULL_FIRST");
        assertEquals(MsgStatus.UNKNOWN, highNullFirst.getStatus());
        assertEquals(1, highNullFirst.getQueryCount());
        assertNotNull(highNullFirst.getNextQueryTime());

        MsgRecord lowNullFirst = msgRecordMapper.selectByMessageId("MSG_45_LOW_NULL_FIRST");
        assertEquals(MsgStatus.UNKNOWN, lowNullFirst.getStatus());
        assertEquals(1, lowNullFirst.getQueryCount());
        assertNotNull(lowNullFirst.getNextQueryTime());

        MsgRecord lowNullMax = msgRecordMapper.selectByMessageId("MSG_45_LOW_NULL_MAX");
        assertEquals(MsgStatus.FAILED, lowNullMax.getStatus());
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), lowNullMax.getErrorCode());
        assertEquals(5, lowNullMax.getQueryCount());
        assertNull(lowNullMax.getNextQueryTime());
        assertNull(lowNullMax.getNextRetryTime());

        // 仅 MSG_45_LOW_MISS 明确 NOT_FOUND 触发了重投；null 绝不盲重发
        verify(mockMq, times(1)).syncSend(eq(MqTopics.SMS_LOW), any(MessageDispatchTask.class));
        verify(mockMq, never()).syncSend(eq(MqTopics.SMS_HIGH), any(Object.class));
    }

    @Test
    void shouldTripCircuitBreakerAcross20And45AfterConsecutiveQueryFailures() {
        RocketMQTemplate mockMq = okMockMq();
        VendorClient mockVendor = mock(VendorClient.class);
        DeliveryReconciler reconciler = newReconciler(mockMq, mockVendor, templateCacheService,
                mock(TaskCancelChecker.class), true, 2);

        insertVendorAccepted("MSG_CB_20_1", "BIZ_CB_20_1", "SMS", 2, "VENDOR_A", "VA_CB_1", 0, 0);
        insertVendorAccepted("MSG_CB_20_2", "BIZ_CB_20_2", "SMS", 2, "VENDOR_A", "VA_CB_2", 0, 0);
        insertVendorAccepted("MSG_CB_20_3", "BIZ_CB_20_3", "SMS", 2, "VENDOR_A", "VA_CB_3", 0, 0);
        insertUnknown("MSG_CB_45_1", "BIZ_CB_45_1", "SMS", 2, 0, LocalDateTime.now().plusHours(1));

        when(mockVendor.queryDeliveryStatus(any(), anyString())).thenReturn(null);

        reconciler.reconcileAll();

        // 连续 2 次查单失败即短路：第 3 条 20 与后续 45 本轮直接跳过，保护调度线程
        verify(mockVendor, times(2)).queryDeliveryStatus(any(), anyString());
        assertEquals(1, msgRecordMapper.selectByMessageId("MSG_CB_20_1").getQueryCount());
        assertEquals(1, msgRecordMapper.selectByMessageId("MSG_CB_20_2").getQueryCount());
        assertEquals(0, msgRecordMapper.selectByMessageId("MSG_CB_20_3").getQueryCount());
        assertEquals(0, msgRecordMapper.selectByMessageId("MSG_CB_45_1").getQueryCount());
    }

    @Test
    void shouldConservativelyDropExpired45InPushOnlyModeWithoutQueryingVendor() {
        RocketMQTemplate mockMq = okMockMq();
        VendorClient mockVendor = mock(VendorClient.class);
        DeliveryReconciler pushOnly = newReconciler(mockMq, mockVendor, templateCacheService,
                mock(TaskCancelChecker.class), false, 5);

        insertVendorAccepted("MSG_PUSH_20", "BIZ_PUSH_20", "SMS", 2, "VENDOR_A", "VA_P_1", 0, 0);
        insertUnknown("MSG_PUSH_45_LOW", "BIZ_PUSH_45_LOW", "SMS", 2, 0, LocalDateTime.now().plusHours(1));
        insertUnknown("MSG_PUSH_45_EXP", "BIZ_PUSH_45_EXP", "SMS", 1, 0, LocalDateTime.now().minusSeconds(10));

        assertEquals(0, pushOnly.reconcileVendorAccepted());
        assertEquals(2, pushOnly.reconcileUnknown());

        verify(mockVendor, never()).queryDeliveryStatus(any(), anyString());
        verify(mockMq, never()).syncSend(anyString(), any(Object.class));

        assertEquals(MsgStatus.VENDOR_ACCEPTED, msgRecordMapper.selectByMessageId("MSG_PUSH_20").getStatus());

        MsgRecord low = msgRecordMapper.selectByMessageId("MSG_PUSH_45_LOW");
        assertEquals(MsgStatus.FAILED, low.getStatus());
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), low.getErrorCode());

        MsgRecord exp = msgRecordMapper.selectByMessageId("MSG_PUSH_45_EXP");
        assertEquals(MsgStatus.FAILED, exp.getStatus());
        assertEquals(ErrorCode.MESSAGE_EXPIRED.getCode(), exp.getErrorCode());
    }

    @Test
    void shouldRouteLegacyNullChannelEmail45ToCompensationWithoutCallingSmsVendor() {
        RocketMQTemplate mockMq = okMockMq();
        VendorClient mockVendor = mock(VendorClient.class);
        TemplateCacheService mockTplCache = mock(TemplateCacheService.class);
        when(mockTplCache.getByTemplateCode("LEGACY_EMAIL_TPL")).thenReturn(MsgTemplate.builder()
                .templateCode("LEGACY_EMAIL_TPL")
                .channelType("EMAIL")
                .priority(2)
                .build());

        DeliveryReconciler reconciler = newReconciler(mockMq, mockVendor, mockTplCache,
                mock(TaskCancelChecker.class), true, 5);

        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_45_LEGACY_EMAIL")
                .bizId("BIZ_45_LEGACY_EMAIL")
                .templateCode("LEGACY_EMAIL_TPL")
                .receiver("alice@example.com")
                .renderedContent("历史邮件")
                .status(MsgStatus.UNKNOWN)
                .expireTime(LocalDateTime.now().plusHours(1))
                .nextQueryTime(LocalDateTime.now().minusSeconds(5))
                .build());

        assertEquals(1, reconciler.reconcileUnknown());

        verify(mockVendor, never()).queryDeliveryStatus(any(), anyString());
        verify(mockMq, times(1)).syncSend(eq(MqTopics.EMAIL), any(MessageDispatchTask.class));
        MsgRecord requeued = msgRecordMapper.selectByMessageId("MSG_45_LEGACY_EMAIL");
        assertEquals(MsgStatus.ACCEPTED, requeued.getStatus());
        assertEquals(1, requeued.getRequeueCount());
    }

    private RocketMQTemplate okMockMq() {
        RocketMQTemplate mockMq = mock(RocketMQTemplate.class);
        SendResult ok = new SendResult();
        ok.setSendStatus(SendStatus.SEND_OK);
        when(mockMq.syncSend(anyString(), any(Object.class))).thenReturn(ok);
        return mockMq;
    }

    private DeliveryReconciler newReconciler(RocketMQTemplate mq,
                                             VendorClient vendorClient,
                                             TemplateCacheService tplCache,
                                             TaskCancelChecker cancelChecker,
                                             boolean queryEnabled,
                                             int maxConsecutiveFailures) {
        StatusReaperProperties props = new StatusReaperProperties();
        props.setVendorQueryEnabled(queryEnabled);
        props.setMaxConsecutiveQueryFailures(maxConsecutiveFailures);
        CompensationPolicy policy = new CompensationPolicy(
                msgRecordMapper, props, mq, tplCache, cancelChecker);
        return new DeliveryReconciler(msgRecordMapper, props, vendorClient, callbackService, policy);
    }

    private void insertVendorAccepted(String messageId, String bizId, String channelType, int priority,
                                      String vendorCode, String vendorMsgId, int queryCount, int requeueCount) {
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
                .requeueCount(requeueCount)
                .expireTime(LocalDateTime.now().plusHours(1))
                .build());
        backdate(messageId, 10);
    }

    private void insertUnknown(String messageId, String bizId, String channelType,
                               int priority, int queryCount, LocalDateTime expireTime) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType(channelType)
                .priority(priority)
                .receiver("13800138000")
                .renderedContent("超时消息")
                .status(MsgStatus.UNKNOWN)
                .errorCode(ErrorCode.VENDOR_TIMEOUT.getCode())
                .failReason("调用超时")
                .queryCount(queryCount)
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
