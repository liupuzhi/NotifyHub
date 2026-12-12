package com.notifyhub.core.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.MsgLogEvent;
import com.notifyhub.core.service.TemplateCacheService;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V5 入口全栈集成测试（{@code notify.log-bus.enabled=true}）：
 * 验证发送链路经过完整责任链与真实 Redis 防重后零同步写 MySQL，改为向业务主题与 {@link MqTopics#MSG_LOG} 投递事件。
 */
@SpringBootTest(properties = "notify.log-bus.enabled=true")
@ActiveProfiles("test")
@AutoConfigureMockMvc
class MessageSendLogBusIntegrationTest {

    private static final String BIZ_OK = "BIZ_LOGBUS_OK_001";
    private static final String BIZ_SENSITIVE = "BIZ_LOGBUS_SENSITIVE_001";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private TemplateCacheService templateCacheService;

    @MockitoSpyBean
    private RocketMQTemplate rocketMQTemplate;

    @BeforeEach
    @AfterEach
    void cleanup() {
        stringRedisTemplate.delete(List.of(
                RedisKeys.idempotencyKey(BIZ_OK),
                RedisKeys.idempotencyKey(BIZ_SENSITIVE)));
        templateCacheService.evictAllLayers("SMS_LOGIN_OTP");
    }

    private SendResult sendOk() {
        SendResult result = new SendResult();
        result.setSendStatus(SendStatus.SEND_OK);
        return result;
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldDispatchTaskAndPublishLogEventWithoutWritingMySqlAndBlockDuplicateAtRedis() throws Exception {
        doReturn(sendOk()).when(rocketMQTemplate).syncSend(eq(MqTopics.SMS_HIGH), any(Message.class), anyLong());
        doReturn(sendOk()).when(rocketMQTemplate).syncSend(eq(MqTopics.MSG_LOG), any(Message.class), anyLong());

        String body = """
                {
                  "bizId": "%s",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "13800138000",
                  "params": {"code": "654321"}
                }
                """.formatted(BIZ_OK);

        MvcResult result = mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.status").value(MsgStatus.ACCEPTED))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        String messageId = root.path("data").path("messageId").asText();
        assertNotNull(messageId);

        // V5 模式入口零同步写 MySQL
        assertNull(msgRecordMapper.selectByBizId(BIZ_OK), "V5 日志总线模式入口不得同步 INSERT msg_record");

        ArgumentCaptor<Message<MessageDispatchTask>> taskCaptor = ArgumentCaptor.forClass(Message.class);
        verify(rocketMQTemplate).syncSend(eq(MqTopics.SMS_HIGH), taskCaptor.capture(), anyLong());
        MessageDispatchTask dispatched = taskCaptor.getValue().getPayload();
        assertEquals(messageId, dispatched.getMessageId());
        assertEquals(BIZ_OK, dispatched.getBizId());

        ArgumentCaptor<Message<MsgLogEvent>> logCaptor = ArgumentCaptor.forClass(Message.class);
        verify(rocketMQTemplate).syncSend(eq(MqTopics.MSG_LOG), logCaptor.capture(), anyLong());
        MsgLogEvent logEvent = logCaptor.getValue().getPayload();
        assertTrue(logEvent.isCreateEvent());
        assertEquals(messageId, logEvent.getMessageId());
        assertEquals(BIZ_OK, logEvent.getBizId());
        assertEquals(MsgStatus.ACCEPTED, logEvent.getStatus());
        assertEquals("SMS_LOGIN_OTP", logEvent.getTemplateCode());
        assertEquals("您的登录验证码是 654321，5分钟内有效。", logEvent.getRenderedContent());

        // 同 bizId 重放直接由 Redis SETNX 挡住，不产生额外 MQ 投递
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.DUPLICATE_BIZ_ID.getCode()));
    }

    @Test
    void shouldRejectRiskInterceptionWithoutPublishingLogEventAndReleaseIdempotencyKey() throws Exception {
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bizId": "%s",
                                  "templateCode": "SMS_LOGIN_OTP",
                                  "receiver": "13800138000",
                                  "params": {"code": "赌博123"}
                                }
                                """.formatted(BIZ_SENSITIVE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SENSITIVE_WORD_INTERCEPTED.getCode()));

        verify(rocketMQTemplate, never()).syncSend(eq(MqTopics.SMS_HIGH), any(Message.class), anyLong());
        verify(rocketMQTemplate, never()).syncSend(eq(MqTopics.MSG_LOG), any(Message.class), anyLong());
        assertNull(msgRecordMapper.selectByBizId(BIZ_SENSITIVE));
        assertFalse(Boolean.TRUE.equals(stringRedisTemplate.hasKey(RedisKeys.idempotencyKey(BIZ_SENSITIVE))),
                "风控拦截后应释放 Redis 防重键，允许上游修正参数后复用原 bizId 重试");
    }
}
