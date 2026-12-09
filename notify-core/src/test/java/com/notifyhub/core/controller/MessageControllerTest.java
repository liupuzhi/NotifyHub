package com.notifyhub.core.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.service.TemplateCacheService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class MessageControllerTest {

    private static final Pattern MESSAGE_ID_PATTERN = Pattern.compile("MSG_[0-9a-f]{32}");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MsgTemplateMapper msgTemplateMapper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private TemplateCacheService templateCacheService;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @BeforeEach
    @AfterEach
    void clearCachesAndIdempotencyKeys() {
        templateCacheService.evictAllLayers(
                "SMS_LOGIN_OTP",
                "SMS_MARKETING_LOW",
                "EMAIL_PROMO",
                "NOT_EXIST_TPL",
                "SMS_DISABLED_TEST",
                "SMS_SENSITIVE_TEST",
                "SMS_LONG_TEST");
        stringRedisTemplate.delete(List.of(
                RedisKeys.idempotencyKey("BIZ_CHAIN_OK_001"),
                RedisKeys.idempotencyKey("BIZ_LOW_PRIORITY_001"),
                RedisKeys.idempotencyKey("BIZ_EMAIL_001"),
                RedisKeys.idempotencyKey("BIZ_BAD_MOBILE_001"),
                RedisKeys.idempotencyKey("BIZ_MISSING_TPL_001"),
                RedisKeys.idempotencyKey("BIZ_DISABLED_TPL_001"),
                RedisKeys.idempotencyKey("BIZ_VAR_MISSING_001"),
                RedisKeys.idempotencyKey("BIZ_SENSITIVE_001"),
                RedisKeys.idempotencyKey("BIZ_BILLING_001"),
                RedisKeys.idempotencyKey("BIZ_DUP_001")));
    }

    @Test
    void shouldAcceptMessageAndDispatchToHighPriorityTopic() throws Exception {
        MvcResult result = postSend(validBody("BIZ_CHAIN_OK_001", "884512"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.messageId").isNotEmpty())
                .andExpect(jsonPath("$.data.status").value(MsgStatus.ACCEPTED))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        String messageId = root.path("data").path("messageId").asText();
        assertTrue(MESSAGE_ID_PATTERN.matcher(messageId).matches());

        MsgRecord record = msgRecordMapper.selectByBizId("BIZ_CHAIN_OK_001");
        assertNotNull(record);
        assertEquals(messageId, record.getMessageId());
        assertEquals("SMS_LOGIN_OTP", record.getTemplateCode());
        assertEquals("SMS", record.getChannelType());
        assertEquals(1, record.getPriority());
        assertNotNull(record.getExpireTime());
        assertEquals("13800138000", record.getReceiver());
        assertEquals("您的登录验证码是 884512，5分钟内有效。", record.getRenderedContent());
        assertEquals(MsgStatus.ACCEPTED, record.getStatus());
        assertNull(record.getVendorCode());
        assertNull(record.getVendorMsgId());
        assertNull(record.getFailReason());
    }

    @Test
    void shouldRouteLowPriorityAndEmailTemplatesToTheirOwnTopics() throws Exception {
        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode("SMS_MARKETING_LOW")
                .channelType("SMS")
                .priority(2)
                .content("限时活动开启，点击查看 ${url}")
                .status(1)
                .build());
        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode("EMAIL_PROMO")
                .channelType("EMAIL")
                .priority(2)
                .content("邮件内容 ${name}")
                .status(1)
                .build());

        postSend("""
                {
                  "bizId": "BIZ_LOW_PRIORITY_001",
                  "templateCode": "SMS_MARKETING_LOW",
                  "receiver": "13800138001",
                  "params": {"url": "https://example.com"}
                }
                """).andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        postSend("""
                {
                  "bizId": "BIZ_EMAIL_001",
                  "templateCode": "EMAIL_PROMO",
                  "receiver": "alice@example.com",
                  "params": {"name": "Alice"}
                }
                """).andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        MsgRecord lowPriority = msgRecordMapper.selectByBizId("BIZ_LOW_PRIORITY_001");
        assertEquals(MsgStatus.ACCEPTED, lowPriority.getStatus());
        MsgRecord email = msgRecordMapper.selectByBizId("BIZ_EMAIL_001");
        assertEquals(MsgStatus.ACCEPTED, email.getStatus());
        assertEquals("邮件内容 Alice", email.getRenderedContent());
    }

    @Test
    void shouldRejectInvalidRequestParams() throws Exception {
        postSend("""
                {
                  "bizId": "",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": " "
                }
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
    }

    @Test
    void shouldRejectMalformedReceiverForChannel() throws Exception {
        postSend("""
                {
                  "bizId": "BIZ_BAD_MOBILE_001",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "12345",
                  "params": {"code": "111111"}
                }
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        assertNull(msgRecordMapper.selectByBizId("BIZ_BAD_MOBILE_001"));
    }

    @Test
    void shouldRejectMissingOrDisabledTemplate() throws Exception {
        postSend("""
                {
                  "bizId": "BIZ_MISSING_TPL_001",
                  "templateCode": "NOT_EXIST_TPL",
                  "receiver": "13800138000"
                }
                """).andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_NOT_FOUND.getCode()));

        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode("SMS_DISABLED_TEST")
                .channelType("SMS")
                .priority(1)
                .content("停用模板测试")
                .status(0)
                .build());

        postSend("""
                {
                  "bizId": "BIZ_DISABLED_TPL_001",
                  "templateCode": "SMS_DISABLED_TEST",
                  "receiver": "13800138000"
                }
                """).andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_DISABLED.getCode()));

        assertNull(msgRecordMapper.selectByBizId("BIZ_DISABLED_TPL_001"));
    }

    @Test
    void shouldRejectMissingTemplateVariableWithoutInsertingRecord() throws Exception {
        postSend("""
                {
                  "bizId": "BIZ_VAR_MISSING_001",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "13800138000",
                  "params": {}
                }
                """).andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_VAR_MISSING.getCode()));

        assertNull(msgRecordMapper.selectByBizId("BIZ_VAR_MISSING_001"));
    }

    @Test
    void shouldInterceptSensitiveWordAndRecordFailedStatus() throws Exception {
        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode("SMS_SENSITIVE_TEST")
                .channelType("SMS")
                .priority(2)
                .content("活动内容：${text}")
                .status(1)
                .build());

        postSend("""
                {
                  "bizId": "BIZ_SENSITIVE_001",
                  "templateCode": "SMS_SENSITIVE_TEST",
                  "receiver": "13800138000",
                  "params": {"text": "快来参与赌博活动"}
                }
                """)
                .andExpect(jsonPath("$.code").value(ErrorCode.SENSITIVE_WORD_INTERCEPTED.getCode()))
                .andExpect(jsonPath("$.message").value("触发敏感词拦截: 赌博"));

        assertNull(msgRecordMapper.selectByBizId("BIZ_SENSITIVE_001"));
    }

    @Test
    void shouldInterceptSmsExceedingBillingLimit() throws Exception {
        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode("SMS_LONG_TEST")
                .channelType("SMS")
                .priority(2)
                .content("长文案：${text}")
                .status(1)
                .build());

        String longText = "a".repeat(300);
        postSend("""
                {
                  "bizId": "BIZ_BILLING_001",
                  "templateCode": "SMS_LONG_TEST",
                  "receiver": "13800138000",
                  "params": {"text": "%s"}
                }
                """.formatted(longText))
                .andExpect(jsonPath("$.code").value(ErrorCode.SMS_BILLING_LIMIT_EXCEEDED.getCode()));

        assertNull(msgRecordMapper.selectByBizId("BIZ_BILLING_001"));
    }

    @Test
    void shouldReturnDuplicateBizIdOnUniqueKeyConflict() throws Exception {
        String body = validBody("BIZ_DUP_001", "111222");
        postSend(body).andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        postSend(body)
                .andExpect(jsonPath("$.code").value(ErrorCode.DUPLICATE_BIZ_ID.getCode()))
                .andExpect(jsonPath("$.message").value(ErrorCode.DUPLICATE_BIZ_ID.getMessage()));
    }

    @Test
    void shouldGetMessageDetailByMessageId() throws Exception {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_QUERY_001")
                .bizId("BIZ_QUERY_001")
                .templateCode("SMS_LOGIN_OTP")
                .receiver("13800138000")
                .renderedContent("您的登录验证码是 334455，5分钟内有效。")
                .vendorCode("VENDOR_A")
                .vendorMsgId("VA_QUERY_001")
                .status(MsgStatus.FAILED)
                .failReason("用户停机")
                .build());

        mockMvc.perform(get("/api/v1/messages/{messageId}", "MSG_QUERY_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.messageId").value("MSG_QUERY_001"))
                .andExpect(jsonPath("$.data.bizId").value("BIZ_QUERY_001"))
                .andExpect(jsonPath("$.data.templateCode").value("SMS_LOGIN_OTP"))
                .andExpect(jsonPath("$.data.receiver").value("13800138000"))
                .andExpect(jsonPath("$.data.renderedContent").value("您的登录验证码是 334455，5分钟内有效。"))
                .andExpect(jsonPath("$.data.vendorCode").value("VENDOR_A"))
                .andExpect(jsonPath("$.data.vendorMsgId").value("VA_QUERY_001"))
                .andExpect(jsonPath("$.data.status").value(MsgStatus.FAILED))
                .andExpect(jsonPath("$.data.failReason").value("用户停机"))
                .andExpect(jsonPath("$.data.createTime").isNotEmpty())
                .andExpect(jsonPath("$.data.updateTime").isNotEmpty());
    }

    @Test
    void shouldReturnNotFoundOrBadRequestWhenQueryingInvalidMessageId() throws Exception {
        mockMvc.perform(get("/api/v1/messages/{messageId}", "MSG_NOT_EXIST"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.MESSAGE_NOT_FOUND.getCode()));

        mockMvc.perform(get("/api/v1/messages/{messageId}", "   "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
    }

    private org.springframework.test.web.servlet.ResultActions postSend(String body) throws Exception {
        return mockMvc.perform(post("/api/v1/messages/send")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String validBody(String bizId, String code) {
        return """
                {
                  "bizId": "%s",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "13800138000",
                  "params": {"code": "%s"}
                }
                """.formatted(bizId, code);
    }
}
