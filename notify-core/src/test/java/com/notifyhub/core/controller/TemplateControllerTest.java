package com.notifyhub.core.controller;

import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.entity.MsgTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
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
}
