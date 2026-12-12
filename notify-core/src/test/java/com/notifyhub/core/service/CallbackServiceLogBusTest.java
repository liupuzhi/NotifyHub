package com.notifyhub.core.service;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.LogBusProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.dto.SmsCallbackReq;
import com.notifyhub.core.mq.MsgLogEvent;
import com.notifyhub.core.mq.MsgLogEventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * V5 回调接口日志总线模式（{@code notify.log-bus.enabled=true}）单元测试：
 * 验证回执零查库、零直写 MySQL，仅校验并投递 {@link MsgLogEvent} 至 {@code MSG_LOG_TOPIC}。
 */
class CallbackServiceLogBusTest {

    private MsgRecordMapper msgRecordMapper;
    private MsgLogEventPublisher msgLogEventPublisher;
    private CallbackService callbackService;

    @BeforeEach
    void setUp() {
        msgRecordMapper = mock(MsgRecordMapper.class);
        msgLogEventPublisher = mock(MsgLogEventPublisher.class);
        LogBusProperties logBusProperties = new LogBusProperties();
        logBusProperties.setEnabled(true);
        callbackService = new CallbackService(msgRecordMapper, logBusProperties, msgLogEventPublisher);
    }

    @Test
    void shouldPublishDeliveredEventWithoutTouchingDatabase() {
        SmsCallbackReq req = new SmsCallbackReq();
        req.setVendorCode("  VENDOR_A  ");
        req.setMessageId("  MSG_CB_V5_1  ");
        req.setVendorMsgId("  VA_CB_V5_1  ");
        req.setDelivered(true);
        req.setFailReason("应忽略的多余失败文案");

        callbackService.handleSmsCallback(req);

        verifyNoInteractions(msgRecordMapper);
        ArgumentCaptor<MsgLogEvent> captor = ArgumentCaptor.forClass(MsgLogEvent.class);
        verify(msgLogEventPublisher).publish(captor.capture());

        MsgLogEvent event = captor.getValue();
        assertEquals(MsgLogEvent.TYPE_TRANSITION, event.getEventType());
        assertEquals("VENDOR_A", event.getVendorCode());
        assertEquals("MSG_CB_V5_1", event.getMessageId());
        assertEquals("VA_CB_V5_1", event.getVendorMsgId());
        assertEquals(MsgStatus.DELIVERED, event.getStatus());
        assertNull(event.getFailReason());
    }

    @Test
    void shouldPublishFailedEventWithNormalizedReasonAndAutoRetryDisabled() {
        SmsCallbackReq req = new SmsCallbackReq();
        req.setVendorMsgId("VA_CB_FAIL_ONLY");
        req.setDelivered(false);
        req.setFailReason("x".repeat(300));

        callbackService.handleSmsCallback(req);

        verifyNoInteractions(msgRecordMapper);
        ArgumentCaptor<MsgLogEvent> captor = ArgumentCaptor.forClass(MsgLogEvent.class);
        verify(msgLogEventPublisher).publish(captor.capture());

        MsgLogEvent event = captor.getValue();
        assertEquals(MsgLogEvent.TYPE_TRANSITION, event.getEventType());
        assertNull(event.getMessageId());
        assertEquals("VA_CB_FAIL_ONLY", event.getVendorMsgId());
        assertEquals(MsgStatus.FAILED, event.getStatus());
        assertEquals(255, event.getFailReason().length());
        assertEquals(Boolean.FALSE, event.getScheduleAutoRetry());
        assertNull(event.getErrorCode());
    }

    @Test
    void shouldUseDefaultFailReasonWhenBlankOnFailedCallback() {
        SmsCallbackReq req = new SmsCallbackReq();
        req.setMessageId("MSG_CB_FAIL_DEFAULT");
        req.setDelivered(false);
        req.setFailReason("   ");

        callbackService.handleSmsCallback(req);

        ArgumentCaptor<MsgLogEvent> captor = ArgumentCaptor.forClass(MsgLogEvent.class);
        verify(msgLogEventPublisher).publish(captor.capture());
        assertEquals(MsgStatus.FAILED, captor.getValue().getStatus());
        assertEquals("外部通道投递失败", captor.getValue().getFailReason());
        verifyNoInteractions(msgRecordMapper);
    }

    @Test
    void shouldPublishVendorAcceptedEventForStatus20InterferenceReplay() {
        SmsCallbackReq req = new SmsCallbackReq();
        req.setVendorCode("VENDOR_B");
        req.setMessageId("MSG_CB_REPLAY_20");
        req.setVendorMsgId("VB_20");
        req.setDelivered(false);
        req.setStatus(MsgStatus.VENDOR_ACCEPTED);

        callbackService.handleSmsCallback(req);

        verifyNoInteractions(msgRecordMapper);
        ArgumentCaptor<MsgLogEvent> captor = ArgumentCaptor.forClass(MsgLogEvent.class);
        verify(msgLogEventPublisher).publish(captor.capture());

        MsgLogEvent event = captor.getValue();
        assertEquals(MsgLogEvent.TYPE_TRANSITION, event.getEventType());
        assertEquals("VENDOR_B", event.getVendorCode());
        assertEquals("MSG_CB_REPLAY_20", event.getMessageId());
        assertEquals("VB_20", event.getVendorMsgId());
        assertEquals(MsgStatus.VENDOR_ACCEPTED, event.getStatus());
        assertNull(event.getFailReason());
    }

    @Test
    void shouldRejectMissingIdentifiersOrInvalidStatusWithoutPublishing() {
        SmsCallbackReq missingIds = new SmsCallbackReq();
        missingIds.setDelivered(true);
        BizException ex1 = assertThrows(BizException.class, () -> callbackService.handleSmsCallback(missingIds));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), ex1.getCode());

        SmsCallbackReq invalidStatus = new SmsCallbackReq();
        invalidStatus.setMessageId("MSG_BAD_STATUS");
        invalidStatus.setDelivered(true);
        invalidStatus.setStatus(MsgStatus.ACCEPTED);
        BizException ex2 = assertThrows(BizException.class, () -> callbackService.handleSmsCallback(invalidStatus));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), ex2.getCode());

        verifyNoInteractions(msgRecordMapper, msgLogEventPublisher);
    }

    @Test
    void shouldPropagateSystemErrorWhenLogBusPublishFails() {
        doThrow(new BizException(ErrorCode.SYSTEM_ERROR, "broker down"))
                .when(msgLogEventPublisher).publish(any(MsgLogEvent.class));

        SmsCallbackReq req = new SmsCallbackReq();
        req.setMessageId("MSG_CB_MQ_ERR");
        req.setDelivered(true);

        BizException ex = assertThrows(BizException.class, () -> callbackService.handleSmsCallback(req));
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), ex.getCode());
        assertFalse(ex.getMessage().isBlank());
        verifyNoInteractions(msgRecordMapper);
    }
}
