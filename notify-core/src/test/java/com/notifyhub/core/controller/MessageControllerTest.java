package com.notifyhub.core.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.client.VendorClient;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.model.entity.MsgTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MessageControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MsgTemplateMapper msgTemplateMapper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @MockitoBean
    private VendorClient vendorClient;

    @Test
    void shouldSendMessageSynchronouslyAndUpdateRecordToVendorAccepted() throws Exception {
        when(vendorClient.sendViaVendorA(anyString(), eq("13800138000"), eq("您的登录验证码是 884512，5分钟内有效。")))
                .thenReturn("VA_10001");

        String body = """
                {
                  "bizId": "BIZ_SEND_SUCCESS_001",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "13800138000",
                  "params": {
                    "code": "884512"
                  }
                }
                """;

        MvcResult result = mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.messageId").isNotEmpty())
                .andExpect(jsonPath("$.data.status").value(MsgStatus.VENDOR_ACCEPTED))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        String messageId = root.path("data").path("messageId").asText();
        assertTrue(messageId.startsWith("MSG_"));

        MsgRecord record = msgRecordMapper.selectByBizId("BIZ_SEND_SUCCESS_001");
        assertNotNull(record);
        assertEquals(messageId, record.getMessageId());
        assertEquals("SMS_LOGIN_OTP", record.getTemplateCode());
        assertEquals("13800138000", record.getReceiver());
        assertEquals("您的登录验证码是 884512，5分钟内有效。", record.getRenderedContent());
        assertEquals(VendorClient.VENDOR_A_CODE, record.getVendorCode());
        assertEquals("VA_10001", record.getVendorMsgId());
        assertEquals(MsgStatus.VENDOR_ACCEPTED, record.getStatus());
        assertNull(record.getFailReason());

        verify(vendorClient).sendViaVendorA(messageId, "13800138000", "您的登录验证码是 884512，5分钟内有效。");
    }

    @Test
    void shouldRejectInvalidRequestParams() throws Exception {
        String body = """
                {
                  "bizId": "",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": " "
                }
                """;

        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        verifyNoInteractions(vendorClient);
    }

    @Test
    void shouldRejectMissingOrDisabledOrNonSmsTemplate() throws Exception {
        String missingTplBody = """
                {
                  "bizId": "BIZ_MISSING_TPL_001",
                  "templateCode": "NOT_EXIST_TPL",
                  "receiver": "13800138000"
                }
                """;
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(missingTplBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_NOT_FOUND.getCode()));

        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode("SMS_DISABLED_TEST")
                .channelType("SMS")
                .priority(1)
                .content("停用模板测试")
                .status(0)
                .build());
        String disabledTplBody = """
                {
                  "bizId": "BIZ_DISABLED_TPL_001",
                  "templateCode": "SMS_DISABLED_TEST",
                  "receiver": "13800138000"
                }
                """;
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(disabledTplBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_DISABLED.getCode()));

        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode("EMAIL_PROMO_TEST")
                .channelType("EMAIL")
                .priority(2)
                .content("邮件内容 ${name}")
                .status(1)
                .build());
        String emailTplBody = """
                {
                  "bizId": "BIZ_EMAIL_TPL_001",
                  "templateCode": "EMAIL_PROMO_TEST",
                  "receiver": "test@example.com",
                  "params": {
                    "name": "Alice"
                  }
                }
                """;
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(emailTplBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        verifyNoInteractions(vendorClient);
    }

    @Test
    void shouldRejectMissingTemplateVariableWithoutInsertingRecord() throws Exception {
        String body = """
                {
                  "bizId": "BIZ_VAR_MISSING_001",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "13800138000",
                  "params": {}
                }
                """;

        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_VAR_MISSING.getCode()));

        assertNull(msgRecordMapper.selectByBizId("BIZ_VAR_MISSING_001"));
        verifyNoInteractions(vendorClient);
    }

    @Test
    void shouldReturnDuplicateBizIdOnUniqueKeyConflict() throws Exception {
        when(vendorClient.sendViaVendorA(anyString(), eq("13800138000"), anyString()))
                .thenReturn("VA_10002");

        String body = """
                {
                  "bizId": "BIZ_DUP_001",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "13800138000",
                  "params": {
                    "code": "111222"
                  }
                }
                """;

        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.DUPLICATE_BIZ_ID.getCode()))
                .andExpect(jsonPath("$.message").value(ErrorCode.DUPLICATE_BIZ_ID.getMessage()));

        verify(vendorClient, times(1)).sendViaVendorA(anyString(), eq("13800138000"), anyString());
    }

    @Test
    void shouldMarkRecordFailedWhenVendorACallFails() throws Exception {
        when(vendorClient.sendViaVendorA(anyString(), eq("13800138000"), anyString()))
                .thenThrow(new BizException(ErrorCode.VENDOR_CALL_FAILED, "VENDOR_A返回异常状态: 500"));

        String body = """
                {
                  "bizId": "BIZ_VENDOR_FAIL_001",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "13800138000",
                  "params": {
                    "code": "654321"
                  }
                }
                """;

        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.VENDOR_CALL_FAILED.getCode()))
                .andExpect(jsonPath("$.message").value("VENDOR_A返回异常状态: 500"));

        MsgRecord failed = msgRecordMapper.selectByBizId("BIZ_VENDOR_FAIL_001");
        assertNotNull(failed);
        assertEquals(MsgStatus.FAILED, failed.getStatus());
        assertEquals(VendorClient.VENDOR_A_CODE, failed.getVendorCode());
        assertNull(failed.getVendorMsgId());
        assertEquals("VENDOR_A返回异常状态: 500", failed.getFailReason());
    }

    @Test
    void shouldTruncateLongFailReasonWhenUnexpectedExceptionOccurs() throws Exception {
        String longMessage = "x".repeat(300);
        when(vendorClient.sendViaVendorA(anyString(), eq("13800138000"), anyString()))
                .thenThrow(new RuntimeException(longMessage));

        String body = """
                {
                  "bizId": "BIZ_VENDOR_FAIL_002",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "13800138000",
                  "params": {
                    "code": "999888"
                  }
                }
                """;

        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.VENDOR_CALL_FAILED.getCode()));

        MsgRecord failed = msgRecordMapper.selectByBizId("BIZ_VENDOR_FAIL_002");
        assertNotNull(failed);
        assertEquals(MsgStatus.FAILED, failed.getStatus());
        assertNotNull(failed.getFailReason());
        assertEquals(255, failed.getFailReason().length());
    }

    @Test
    void shouldGetMessageDetailByMessageId() throws Exception {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_QUERY_001")
                .bizId("BIZ_QUERY_001")
                .templateCode("SMS_LOGIN_OTP")
                .receiver("13800138000")
                .renderedContent("您的登录验证码是 334455，5分钟内有效。")
                .vendorCode(VendorClient.VENDOR_A_CODE)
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
}
