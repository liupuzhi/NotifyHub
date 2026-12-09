package com.notifyhub.core.controller;

import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.entity.MsgTemplate;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class TemplateControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MsgTemplateMapper msgTemplateMapper;

    @Autowired
    private TemplateCacheService templateCacheService;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @BeforeEach
    @AfterEach
    void clearTemplateCaches() {
        templateCacheService.evictAllLayers("SMS_LOGIN_OTP", "SMS_PROMO_TEST", "NOT_EXIST_CODE", "INVALID_TPL");
    }

    @Test
    void shouldCreateTemplateWithDefaultStatus() throws Exception {
        String body = """
                {
                  "templateCode": "SMS_PROMO_TEST",
                  "channelType": "SMS",
                  "priority": 2,
                  "content": "尊敬的${name}，双十二活动开始啦！"
                }
                """;

        mockMvc.perform(post("/api/v1/templates")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.templateCode").value("SMS_PROMO_TEST"))
                .andExpect(jsonPath("$.data.channelType").value("SMS"))
                .andExpect(jsonPath("$.data.priority").value(2))
                .andExpect(jsonPath("$.data.status").value(1))
                .andExpect(jsonPath("$.data.createTime").isNotEmpty());

        MsgTemplate saved = msgTemplateMapper.selectByTemplateCode("SMS_PROMO_TEST");
        assertNotNull(saved);
        assertEquals(1, saved.getStatus());
    }

    @Test
    void shouldRejectDuplicateTemplateCode() throws Exception {
        String body = """
                {
                  "templateCode": "SMS_LOGIN_OTP",
                  "channelType": "SMS",
                  "priority": 1,
                  "content": "重复模板编码测试 ${code}"
                }
                """;

        mockMvc.perform(post("/api/v1/templates")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_ALREADY_EXISTS.getCode()))
                .andExpect(jsonPath("$.message").value(ErrorCode.TEMPLATE_ALREADY_EXISTS.getMessage()));
    }

    @Test
    void shouldRejectInvalidChannelAndPriority() throws Exception {
        String body = """
                {
                  "templateCode": "INVALID_TPL",
                  "channelType": "PUSH",
                  "priority": 3,
                  "content": "测试内容"
                }
                """;

        mockMvc.perform(post("/api/v1/templates")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
    }

    @Test
    void shouldUpdateTemplateContentAndStatusPartially() throws Exception {
        String disableBody = """
                {
                  "status": 0
                }
                """;

        mockMvc.perform(put("/api/v1/templates/SMS_LOGIN_OTP")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(disableBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.templateCode").value("SMS_LOGIN_OTP"))
                .andExpect(jsonPath("$.data.status").value(0))
                .andExpect(jsonPath("$.data.content").value("您的登录验证码是 ${code}，5分钟内有效。"));

        String updateBody = """
                {
                  "priority": 2,
                  "content": "新验证码：${code}，请勿泄露。",
                  "status": 1
                }
                """;

        mockMvc.perform(put("/api/v1/templates/SMS_LOGIN_OTP")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.priority").value(2))
                .andExpect(jsonPath("$.data.content").value("新验证码：${code}，请勿泄露。"))
                .andExpect(jsonPath("$.data.status").value(1));

        MsgTemplate updated = msgTemplateMapper.selectByTemplateCode("SMS_LOGIN_OTP");
        assertNotNull(updated);
        assertEquals(2, updated.getPriority());
        assertEquals("新验证码：${code}，请勿泄露。", updated.getContent());
    }

    @Test
    void shouldReturnNotFoundWhenUpdatingMissingTemplate() throws Exception {
        String body = """
                {
                  "status": 0
                }
                """;

        mockMvc.perform(put("/api/v1/templates/NOT_EXIST_CODE")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_NOT_FOUND.getCode()));
    }

    @Test
    void shouldRejectEmptyOrBlankUpdate() throws Exception {
        mockMvc.perform(put("/api/v1/templates/SMS_LOGIN_OTP")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        mockMvc.perform(put("/api/v1/templates/SMS_LOGIN_OTP")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\": \"   \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
    }

    @Test
    void shouldSyncRedisL2WithRandomTtlAndInvalidateLocalL1OnTemplateUpdate() throws Exception {
        // 先预热 L1 与 L2
        MsgTemplate before = templateCacheService.getByTemplateCode("SMS_LOGIN_OTP");
        assertNotNull(before);
        assertTrue(templateCacheService.isCachedLocally("SMS_LOGIN_OTP"));

        String updateBody = """
                {
                  "content": "多级缓存热更新文案：${code}"
                }
                """;
        mockMvc.perform(put("/api/v1/templates/SMS_LOGIN_OTP")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.content").value("多级缓存热更新文案：${code}"));

        // 本机 L1 已被精准失效，Redis L2 已同步为新版并带有随机 TTL
        assertFalse(templateCacheService.isCachedLocally("SMS_LOGIN_OTP"));
        String redisKey = RedisKeys.templateCacheKey("SMS_LOGIN_OTP");
        String redisJson = stringRedisTemplate.opsForValue().get(redisKey);
        assertNotNull(redisJson);
        assertTrue(redisJson.contains("多级缓存热更新文案：${code}"));
        Long ttl = stringRedisTemplate.getExpire(redisKey);
        assertNotNull(ttl);
        assertTrue(ttl > 1700L && ttl <= 2100L, "Redis 随机 TTL 应在 (1700, 2100]，实际: " + ttl);

        // 再次读取直接从 L2 回填新版至 L1
        MsgTemplate after = templateCacheService.getByTemplateCode("SMS_LOGIN_OTP");
        assertNotNull(after);
        assertEquals("多级缓存热更新文案：${code}", after.getContent());
        assertTrue(templateCacheService.isCachedLocally("SMS_LOGIN_OTP"));
    }

    @Test
    void shouldCreateAndUpdateTemplateWithTtlSeconds() throws Exception {
        String createBody = """
                {
                  "templateCode": "SMS_PROMO_TEST",
                  "channelType": "SMS",
                  "priority": 1,
                  "ttlSeconds": 45,
                  "content": "您的交易验证码为 ${code}"
                }
                """;
        mockMvc.perform(post("/api/v1/templates")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.ttlSeconds").value(45));

        mockMvc.perform(put("/api/v1/templates/SMS_PROMO_TEST")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ttlSeconds\": 90}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.ttlSeconds").value(90));

        assertEquals(90, msgTemplateMapper.selectByTemplateCode("SMS_PROMO_TEST").getTtlSeconds());
    }
}
