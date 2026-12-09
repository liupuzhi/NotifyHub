package com.notifyhub.core.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.model.entity.MsgTemplate;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
        msgRecordMapper.delete(Wrappers.<MsgRecord>lambdaQuery()
                .likeRight(MsgRecord::getBizId, BIZ_PREFIX));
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
}
