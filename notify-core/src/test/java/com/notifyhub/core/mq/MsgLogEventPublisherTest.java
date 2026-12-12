package com.notifyhub.core.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.LogBusProperties;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.Message;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MsgLogEventPublisherTest {

    private RocketMQTemplate rocketMQTemplate;
    private LogBusProperties properties;
    private MsgLogEventPublisher publisher;

    @BeforeEach
    void setUp() {
        rocketMQTemplate = mock(RocketMQTemplate.class);
        properties = new LogBusProperties();
        properties.setSendTimeoutMs(2500L);
        publisher = new MsgLogEventPublisher(rocketMQTemplate, properties);
    }

    private SendResult sendOk() {
        SendResult result = new SendResult();
        result.setSendStatus(SendStatus.SEND_OK);
        return result;
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldPublishSingleEventWithMessageIdKeyToMsgLogTopic() {
        when(rocketMQTemplate.syncSend(eq(MqTopics.MSG_LOG), any(Message.class), eq(2500L)))
                .thenReturn(sendOk());

        MsgLogEvent event = MsgLogEvent.vendorAccepted("MSG_1001", "VENDOR_A", "VA_1001");
        publisher.publish(event);

        ArgumentCaptor<Message<MsgLogEvent>> captor = ArgumentCaptor.forClass(Message.class);
        verify(rocketMQTemplate).syncSend(eq(MqTopics.MSG_LOG), captor.capture(), eq(2500L));
        Message<MsgLogEvent> sent = captor.getValue();
        assertEquals("MSG_1001", sent.getHeaders().get(RocketMQHeaders.KEYS));
        assertEquals(MsgStatus.VENDOR_ACCEPTED, sent.getPayload().getStatus());
        assertEquals("VENDOR_A", sent.getPayload().getVendorCode());
        assertEquals("VA_1001", sent.getPayload().getVendorMsgId());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldFallbackKeyToVendorMsgIdWhenMessageIdMissing() {
        when(rocketMQTemplate.syncSend(eq(MqTopics.MSG_LOG), any(Message.class), eq(2500L)))
                .thenReturn(sendOk());

        MsgLogEvent event = MsgLogEvent.delivered(null, "VENDOR_A", "VA_ONLY_1");
        publisher.publish(event);

        ArgumentCaptor<Message<MsgLogEvent>> captor = ArgumentCaptor.forClass(Message.class);
        verify(rocketMQTemplate).syncSend(eq(MqTopics.MSG_LOG), captor.capture(), eq(2500L));
        assertEquals("VA_ONLY_1", captor.getValue().getHeaders().get(RocketMQHeaders.KEYS));
    }

    @Test
    void shouldThrowBizExceptionWhenPublishFailsAndSwallowInPublishQuietly() {
        SendResult nonOk = new SendResult();
        nonOk.setSendStatus(SendStatus.FLUSH_DISK_TIMEOUT);
        when(rocketMQTemplate.syncSend(eq(MqTopics.MSG_LOG), any(Message.class), anyLong()))
                .thenReturn(nonOk)
                .thenThrow(new RuntimeException("broker down"));

        MsgLogEvent event = MsgLogEvent.vendorAccepted("MSG_ERR", "VENDOR_A", "VA_ERR");
        BizException ex = assertThrows(BizException.class, () -> publisher.publish(event));
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), ex.getCode());

        assertFalse(publisher.publishQuietly(event));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldChunkBatchPublishByMaxBatchChunkSize() {
        when(rocketMQTemplate.syncSend(eq(MqTopics.MSG_LOG), anyCollection(), eq(2500L)))
                .thenReturn(sendOk());

        List<MsgLogEvent> events = new ArrayList<>(235);
        for (int i = 0; i < 235; i++) {
            events.add(MsgLogEvent.failed("MSG_B_" + i, null, null, null, "群发任务已撤回", false));
        }

        publisher.publishBatch(events);

        ArgumentCaptor<Collection<Message<MsgLogEvent>>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(rocketMQTemplate, times(3)).syncSend(eq(MqTopics.MSG_LOG), captor.capture(), eq(2500L));
        assertEquals(List.of(100, 100, 35),
                captor.getAllValues().stream().map(Collection::size).toList());
    }

    @Test
    void shouldPublishDelayedEventWithSpecifiedDelayLevel() {
        when(rocketMQTemplate.syncSend(eq(MqTopics.MSG_LOG), any(Message.class), eq(2500L), eq(2)))
                .thenReturn(sendOk());

        MsgLogEvent event = MsgLogEvent.delivered("MSG_DELAY", "VENDOR_A", "VA_D");
        event.setRedeliveryCount(1);
        publisher.publishDelayed(event, 2);

        verify(rocketMQTemplate).syncSend(eq(MqTopics.MSG_LOG), any(Message.class), eq(2500L), eq(2));
    }

    @Test
    void shouldRoundTripMsgLogEventJsonViaMessageExt() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        MessageDispatchTask task = MessageDispatchTask.builder()
                .messageId("MSG_JSON_1")
                .bizId("BIZ_JSON_1")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("您的验证码是 123456")
                .createdAtMillis(1_700_000_000_000L)
                .expireAtMillis(1_700_000_060_000L)
                .build();
        MsgLogEvent original = MsgLogEvent.accepted(task);

        MessageExt messageExt = new MessageExt();
        messageExt.setMsgId("RMQ_1");
        messageExt.setBody(objectMapper.writeValueAsBytes(original));

        MsgLogEvent parsed = MsgLogEvent.from(messageExt, objectMapper);
        assertTrue(parsed.isCreateEvent());
        assertEquals("MSG_JSON_1", parsed.getMessageId());
        assertEquals("BIZ_JSON_1", parsed.getBizId());
        assertEquals(MsgStatus.ACCEPTED, parsed.getStatus());
        assertEquals(1_700_000_060_000L, parsed.getExpireAtMillis());
        assertEquals(0, parsed.getRedeliveryCount());
    }
}
