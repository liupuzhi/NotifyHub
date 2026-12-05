package com.notifyhub.core.controller;

import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.entity.MsgTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
}
