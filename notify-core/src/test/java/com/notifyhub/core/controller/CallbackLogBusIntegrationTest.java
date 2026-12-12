package com.notifyhub.core.controller;

import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.MsgLogEvent;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V5 回调接口全栈集成测试（{@code notify.log-bus.enabled=true}）：
 * 验证 {@code POST /api/v1/callback/sms} 在数据库尚无记录（乱序场景）下也能极速校验并投递
 * {@link MsgLogEvent}（30/40/20）至 {@link MqTopics#MSG_LOG} 后立刻响应 HTTP 200。
 */
@SpringBootTest(properties = "notify.log-bus.enabled=true")
@ActiveProfiles("test")
@AutoConfigureMockMvc
class CallbackLogBusIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoSpyBean
    private RocketMQTemplate rocketMQTemplate;

    private SendResult sendOk() {
        SendResult result = new SendResult();
        result.setSendStatus(SendStatus.SEND_OK);
        return result;
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldPublishDeliveredFailedAndInterferenceEventsWithoutRequiringExistingDbRow() throws Exception {
        doReturn(sendOk()).when(rocketMQTemplate).syncSend(eq(MqTopics.MSG_LOG), any(Message.class), anyLong());

        // 1. 30 已送达（即使 msg_record 中尚无该行，V5 回调也不查库直接削峰入队）
        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "vendorCode": "VENDOR_A",
                                  "messageId": "MSG_OUT_OF_ORDER_NOT_IN_DB",
                                  "vendorMsgId": "VA_OOO_1",
                                  "delivered": true
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        // 2. 40 失败回执（仅传 vendorMsgId）
        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "vendorCode": "VENDOR_B",
                                  "vendorMsgId": "VB_FAIL_1",
                                  "delivered": false,
                                  "failReason": "号码空号"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        // 3. 20 通道已受理干扰回执（对应 mock-vendor /mock/callback/replay 乱序测试）
        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "vendorCode": "VENDOR_A",
                                  "messageId": "MSG_OUT_OF_ORDER_NOT_IN_DB",
                                  "vendorMsgId": "VA_OOO_1",
                                  "delivered": false,
                                  "status": 20
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        ArgumentCaptor<Message<MsgLogEvent>> captor = ArgumentCaptor.forClass(Message.class);
        verify(rocketMQTemplate, times(3)).syncSend(eq(MqTopics.MSG_LOG), captor.capture(), anyLong());
        List<Message<MsgLogEvent>> sent = captor.getAllValues();

        MsgLogEvent deliveredEvent = sent.get(0).getPayload();
        assertEquals("MSG_OUT_OF_ORDER_NOT_IN_DB", sent.get(0).getHeaders().get(RocketMQHeaders.KEYS));
        assertEquals(MsgStatus.DELIVERED, deliveredEvent.getStatus());
        assertEquals("VENDOR_A", deliveredEvent.getVendorCode());
        assertEquals("VA_OOO_1", deliveredEvent.getVendorMsgId());
        assertNull(deliveredEvent.getFailReason());

        MsgLogEvent failedEvent = sent.get(1).getPayload();
        assertEquals("VB_FAIL_1", sent.get(1).getHeaders().get(RocketMQHeaders.KEYS));
        assertEquals(MsgStatus.FAILED, failedEvent.getStatus());
        assertEquals("号码空号", failedEvent.getFailReason());
        assertEquals(Boolean.FALSE, failedEvent.getScheduleAutoRetry());

        MsgLogEvent interferenceEvent = sent.get(2).getPayload();
        assertEquals(MsgStatus.VENDOR_ACCEPTED, interferenceEvent.getStatus());
        assertNull(interferenceEvent.getFailReason());
    }

    @Test
    void shouldRejectInvalidCallbackPayloadsWithoutPublishingToLogBus() throws Exception {
        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delivered\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messageId\": \"MSG_1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messageId\": \"MSG_1\", \"delivered\": true, \"status\": 99}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        verify(rocketMQTemplate, never()).syncSend(eq(MqTopics.MSG_LOG), any(Message.class), anyLong());
    }
}
