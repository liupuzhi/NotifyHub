package com.notifyhub.core.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.service.TemplateCacheService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 黑名单管理接口与发送责任链联动集成测试（真实 Redis + 真实 MySQL + 真实 RocketMQ）。
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class BlacklistControllerTest {

    private static final String TEST_MOBILE = "13988880001";
    private static final String TEST_EMAIL = "blacklist-it@example.com";
    private static final String TEST_LOW_SMS_TPL = "SMS_BL_IT_LOW";
    private static final String TEST_LOW_EMAIL_TPL = "EMAIL_BL_IT_LOW";
    private static final String BIZ_PREFIX = "BIZ_BL_IT_";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private MsgTemplateMapper msgTemplateMapper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private TemplateCacheService templateCacheService;

    @BeforeEach
    void setUp() {
        cleanup();
        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode(TEST_LOW_SMS_TPL)
                .channelType("SMS")
                .priority(2)
                .content("黑名单拦截营销短信测试")
                .status(1)
                .build());
        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode(TEST_LOW_EMAIL_TPL)
                .channelType("EMAIL")
                .priority(2)
                .content("黑名单拦截营销邮件测试")
                .status(1)
                .build());
    }

    @AfterEach
    void tearDown() {
        cleanup();
    }

    private void cleanup() {
        stringRedisTemplate.opsForSet().remove(RedisKeys.blacklistKey("SMS"), TEST_MOBILE);
        stringRedisTemplate.opsForSet().remove(RedisKeys.blacklistKey("EMAIL"), TEST_EMAIL);
        msgTemplateMapper.delete(Wrappers.<MsgTemplate>lambdaQuery()
                .in(MsgTemplate::getTemplateCode, TEST_LOW_SMS_TPL, TEST_LOW_EMAIL_TPL));
        templateCacheService.evictAllLayers(TEST_LOW_SMS_TPL, TEST_LOW_EMAIL_TPL, "SMS_LOGIN_OTP");
        msgRecordMapper.delete(Wrappers.<MsgRecord>lambdaQuery()
                .likeRight(MsgRecord::getBizId, BIZ_PREFIX));
        stringRedisTemplate.delete(List.of(
                RedisKeys.idempotencyKey(BIZ_PREFIX + "LOW_SMS"),
                RedisKeys.idempotencyKey(BIZ_PREFIX + "HIGH_OTP"),
                RedisKeys.idempotencyKey(BIZ_PREFIX + "LOW_EMAIL"),
                RedisKeys.idempotencyKey(BIZ_PREFIX + "RETRY_AFTER_UNBLOCK")));
    }

    @Test
    void shouldAddToBlacklistBlockLowPriorityAndAllowHighPriorityOtp() throws Exception {
        // 1. 缺省 channelType 默认落入 notify:blacklist:SMS
        mockMvc.perform(post("/api/v1/blacklist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "receiver": "%s"
                                }
                                """.formatted(TEST_MOBILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.channelType").value("SMS"))
                .andExpect(jsonPath("$.data.receiver").value(TEST_MOBILE))
                .andExpect(jsonPath("$.data.blacklisted").value(true))
                .andExpect(jsonPath("$.data.changed").value(true));

        assertTrue(Boolean.TRUE.equals(
                stringRedisTemplate.opsForSet().isMember(RedisKeys.blacklistKey("SMS"), TEST_MOBILE)));

        // 2. 重复拉黑幂等，changed=false
        mockMvc.perform(post("/api/v1/blacklist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "receiver": "%s",
                                  "channelType": "SMS"
                                }
                                """.formatted(TEST_MOBILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.changed").value(false));

        // 3. 低优营销短信命中黑名单直接拦截，不落 msg_record
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bizId": "%sLOW_SMS",
                                  "templateCode": "%s",
                                  "receiver": "%s"
                                }
                                """.formatted(BIZ_PREFIX, TEST_LOW_SMS_TPL, TEST_MOBILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BLACKLIST_INTERCEPTED.getCode()));
        assertNull(msgRecordMapper.selectByBizId(BIZ_PREFIX + "LOW_SMS"));

        // 4. 高优登录验证码（SMS_LOGIN_OTP, priority=1）默认跳过黑名单正常放行
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bizId": "%sHIGH_OTP",
                                  "templateCode": "SMS_LOGIN_OTP",
                                  "receiver": "%s",
                                  "params": {"code": "654321"}
                                }
                                """.formatted(BIZ_PREFIX, TEST_MOBILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.status").value(MsgStatus.ACCEPTED));
        MsgRecord otpRecord = msgRecordMapper.selectByBizId(BIZ_PREFIX + "HIGH_OTP");
        assertNotNull(otpRecord);
        assertEquals(MsgStatus.ACCEPTED, otpRecord.getStatus());
    }

    @Test
    void shouldAddEmailBlacklistAndInterceptEmailMarketingSend() throws Exception {
        mockMvc.perform(post("/api/v1/blacklist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "receiver": "%s",
                                  "channelType": "EMAIL"
                                }
                                """.formatted(TEST_EMAIL)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.channelType").value("EMAIL"))
                .andExpect(jsonPath("$.data.receiver").value(TEST_EMAIL))
                .andExpect(jsonPath("$.data.blacklisted").value(true))
                .andExpect(jsonPath("$.data.changed").value(true));

        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bizId": "%sLOW_EMAIL",
                                  "templateCode": "%s",
                                  "receiver": "%s"
                                }
                                """.formatted(BIZ_PREFIX, TEST_LOW_EMAIL_TPL, TEST_EMAIL)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BLACKLIST_INTERCEPTED.getCode()));
        assertNull(msgRecordMapper.selectByBizId(BIZ_PREFIX + "LOW_EMAIL"));
    }

    @Test
    void shouldRejectInvalidBlacklistRequests() throws Exception {
        // 缺少 receiver
        mockMvc.perform(post("/api/v1/blacklist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        // SMS 渠道手机号格式非法
        mockMvc.perform(post("/api/v1/blacklist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "receiver": "bad-phone",
                                  "channelType": "SMS"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        // 不支持的渠道类型
        mockMvc.perform(post("/api/v1/blacklist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "receiver": "%s",
                                  "channelType": "PUSH"
                                }
                                """.formatted(TEST_MOBILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
    }

    @Test
    void shouldUnblockReceiverViaDeleteAndRestoreLowPrioritySendWithSameBizId() throws Exception {
        // 1. 先拉黑手机号
        mockMvc.perform(post("/api/v1/blacklist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "receiver": "%s"
                                }
                                """.formatted(TEST_MOBILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        // 2. 低优营销发送被拦截（且未占用 uk_biz_id）
        String retryBody = """
                {
                  "bizId": "%sRETRY_AFTER_UNBLOCK",
                  "templateCode": "%s",
                  "receiver": "%s"
                }
                """.formatted(BIZ_PREFIX, TEST_LOW_SMS_TPL, TEST_MOBILE);
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(retryBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BLACKLIST_INTERCEPTED.getCode()));

        // 3. 调用 DELETE 解封（缺省 channelType 默认 SMS）
        mockMvc.perform(delete("/api/v1/blacklist")
                        .param("receiver", TEST_MOBILE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.channelType").value("SMS"))
                .andExpect(jsonPath("$.data.receiver").value(TEST_MOBILE))
                .andExpect(jsonPath("$.data.blacklisted").value(false))
                .andExpect(jsonPath("$.data.changed").value(true));
        assertFalse(Boolean.TRUE.equals(
                stringRedisTemplate.opsForSet().isMember(RedisKeys.blacklistKey("SMS"), TEST_MOBILE)));

        // 4. 重复解封幂等返回 changed=false
        mockMvc.perform(delete("/api/v1/blacklist")
                        .param("receiver", TEST_MOBILE)
                        .param("channelType", "SMS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.blacklisted").value(false))
                .andExpect(jsonPath("$.data.changed").value(false));

        // 5. 解封后使用相同 bizId 重试低优发送成功受理
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(retryBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.status").value(MsgStatus.ACCEPTED));
        assertNotNull(msgRecordMapper.selectByBizId(BIZ_PREFIX + "RETRY_AFTER_UNBLOCK"));
    }

    @Test
    void shouldUnblockEmailAndRejectInvalidDeleteRequests() throws Exception {
        stringRedisTemplate.opsForSet().add(RedisKeys.blacklistKey("EMAIL"), TEST_EMAIL);

        mockMvc.perform(delete("/api/v1/blacklist")
                        .param("receiver", TEST_EMAIL)
                        .param("channelType", "EMAIL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.channelType").value("EMAIL"))
                .andExpect(jsonPath("$.data.blacklisted").value(false))
                .andExpect(jsonPath("$.data.changed").value(true));
        assertFalse(Boolean.TRUE.equals(
                stringRedisTemplate.opsForSet().isMember(RedisKeys.blacklistKey("EMAIL"), TEST_EMAIL)));

        // 缺少 receiver
        mockMvc.perform(delete("/api/v1/blacklist"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        // receiver 格式不合法
        mockMvc.perform(delete("/api/v1/blacklist")
                        .param("receiver", "invalid-mobile")
                        .param("channelType", "SMS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        // channelType 不合法
        mockMvc.perform(delete("/api/v1/blacklist")
                        .param("receiver", TEST_MOBILE)
                        .param("channelType", "WECHAT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
    }
}
