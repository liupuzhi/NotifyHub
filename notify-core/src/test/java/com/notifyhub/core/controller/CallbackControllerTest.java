package com.notifyhub.core.controller;

import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class CallbackControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Test
    void shouldUpdateStatusToDeliveredByMessageId() throws Exception {
        insertRecord("MSG_CB_001", "BIZ_CB_001", "VA_CB_001", MsgStatus.VENDOR_ACCEPTED);

        String body = """
                {
                  "messageId": "MSG_CB_001",
                  "vendorMsgId": "VA_CB_001",
                  "delivered": true
                }
                """;

        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        MsgRecord updated = msgRecordMapper.selectByMessageId("MSG_CB_001");
        assertNotNull(updated);
        assertEquals(MsgStatus.DELIVERED, updated.getStatus());
        assertEquals("VA_CB_001", updated.getVendorMsgId());
        assertNull(updated.getFailReason());
    }

    @Test
    void shouldUpdateStatusToDeliveredByVendorMsgIdOnly() throws Exception {
        insertRecord("MSG_CB_002", "BIZ_CB_002", "VA_CB_002", MsgStatus.VENDOR_ACCEPTED);

        String body = """
                {
                  "vendorMsgId": "VA_CB_002",
                  "delivered": true
                }
                """;

        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        MsgRecord updated = msgRecordMapper.selectByMessageId("MSG_CB_002");
        assertNotNull(updated);
        assertEquals(MsgStatus.DELIVERED, updated.getStatus());
    }

    @Test
    void shouldBackfillVendorMsgIdWhenInitiallyMissing() throws Exception {
        insertRecord("MSG_CB_003", "BIZ_CB_003", null, MsgStatus.ACCEPTED);

        String body = """
                {
                  "messageId": "MSG_CB_003",
                  "vendorMsgId": "VA_CB_003",
                  "delivered": true
                }
                """;

        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        MsgRecord updated = msgRecordMapper.selectByMessageId("MSG_CB_003");
        assertNotNull(updated);
        assertEquals(MsgStatus.DELIVERED, updated.getStatus());
        assertEquals("VA_CB_003", updated.getVendorMsgId());
    }

    @Test
    void shouldUpdateStatusToFailedWithReasonAndDefaultFallback() throws Exception {
        insertRecord("MSG_CB_004", "BIZ_CB_004", "VA_CB_004", MsgStatus.VENDOR_ACCEPTED);
        insertRecord("MSG_CB_005", "BIZ_CB_005", "VA_CB_005", MsgStatus.VENDOR_ACCEPTED);

        String bodyWithReason = """
                {
                  "messageId": "MSG_CB_004",
                  "vendorMsgId": "VA_CB_004",
                  "delivered": false,
                  "failReason": "号码停机"
                }
                """;
        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyWithReason))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        MsgRecord failedWithReason = msgRecordMapper.selectByMessageId("MSG_CB_004");
        assertNotNull(failedWithReason);
        assertEquals(MsgStatus.FAILED, failedWithReason.getStatus());
        assertEquals("号码停机", failedWithReason.getFailReason());

        String longReason = "r".repeat(300);
        String bodyWithLongReason = String.format("""
                {
                  "vendorMsgId": "VA_CB_005",
                  "delivered": false,
                  "failReason": "%s"
                }
                """, longReason);
        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyWithLongReason))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        MsgRecord failedWithTruncated = msgRecordMapper.selectByMessageId("MSG_CB_005");
        assertNotNull(failedWithTruncated);
        assertEquals(MsgStatus.FAILED, failedWithTruncated.getStatus());
        assertEquals(255, failedWithTruncated.getFailReason().length());
    }

    @Test
    void shouldUseDefaultFailReasonWhenOmitted() throws Exception {
        insertRecord("MSG_CB_006", "BIZ_CB_006", "VA_CB_006", MsgStatus.VENDOR_ACCEPTED);

        String body = """
                {
                  "messageId": "MSG_CB_006",
                  "delivered": false
                }
                """;
        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        MsgRecord failed = msgRecordMapper.selectByMessageId("MSG_CB_006");
        assertNotNull(failed);
        assertEquals(MsgStatus.FAILED, failed.getStatus());
        assertEquals("外部通道投递失败", failed.getFailReason());
    }

    @Test
    void shouldRejectMissingIdentifiersOrDeliveredFlag() throws Exception {
        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delivered\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messageId\": \"MSG_CB_001\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
    }

    @Test
    void shouldReturnNotFoundWhenMessageRecordDoesNotExist() throws Exception {
        String body = """
                {
                  "messageId": "MSG_NOT_EXIST",
                  "delivered": true
                }
                """;

        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.MESSAGE_NOT_FOUND.getCode()));
    }

    @Test
    void shouldResolveUnknownStatusToDeliveredOnCallback() throws Exception {
        insertRecord("MSG_CB_UNKNOWN", "BIZ_CB_UNKNOWN", "VA_CB_UNKNOWN", MsgStatus.UNKNOWN);

        String body = """
                {
                  "messageId": "MSG_CB_UNKNOWN",
                  "vendorMsgId": "VA_CB_UNKNOWN",
                  "delivered": true
                }
                """;

        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        MsgRecord updated = msgRecordMapper.selectByMessageId("MSG_CB_UNKNOWN");
        assertEquals(MsgStatus.DELIVERED, updated.getStatus());
        assertNull(updated.getFailReason());
    }

    @Test
    void shouldClearFailReasonWhenCallbackConfirmsDelivery() throws Exception {
        insertRecord("MSG_CB_CLEAR", "BIZ_CB_CLEAR", "VA_CB_CLEAR", MsgStatus.UNKNOWN);
        MsgRecord stale = msgRecordMapper.selectByMessageId("MSG_CB_CLEAR");
        stale.setFailReason("调用VENDOR_A超时，结果未知");
        msgRecordMapper.updateById(stale);

        String body = """
                {
                  "messageId": "MSG_CB_CLEAR",
                  "delivered": true
                }
                """;

        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        MsgRecord updated = msgRecordMapper.selectByMessageId("MSG_CB_CLEAR");
        assertEquals(MsgStatus.DELIVERED, updated.getStatus());
        assertNull(updated.getFailReason(), "回执确认送达后应清空超时遗留的失败原因");
    }

    @Test
    void shouldClearManualReviewWhenCallbackResolvesUnknown() throws Exception {
        insertRecord("MSG_CB_MANUAL", "BIZ_CB_MANUAL", "VA_CB_MANUAL", MsgStatus.UNKNOWN);
        MsgRecord stale = msgRecordMapper.selectByMessageId("MSG_CB_MANUAL");
        stale.setManualReview(1);
        stale.setFailReason("抢占发送权后未完成外发，结果未知，待人工核对");
        msgRecordMapper.updateById(stale);

        String body = """
                {
                  "messageId": "MSG_CB_MANUAL",
                  "vendorMsgId": "VA_CB_MANUAL",
                  "delivered": true
                }
                """;

        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        MsgRecord updated = msgRecordMapper.selectByMessageId("MSG_CB_MANUAL");
        assertEquals(MsgStatus.DELIVERED, updated.getStatus());
        assertEquals(0, updated.getManualReview(), "回执确认后应清空人工介入标记");
        assertNull(updated.getFailReason());
    }

    @Test
    void shouldNotOverwriteDelivered30WithLateFailureCallback() throws Exception {
        insertRecord("MSG_CB_FINAL", "BIZ_CB_FINAL", "VA_CB_FINAL", MsgStatus.DELIVERED);

        String lateFailureBody = """
                {
                  "vendorCode": "VENDOR_A",
                  "messageId": "MSG_CB_FINAL",
                  "vendorMsgId": "VA_CB_FINAL",
                  "delivered": false,
                  "failReason": "迟到的乱序失败回调"
                }
                """;
        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lateFailureBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        MsgRecord after = msgRecordMapper.selectByMessageId("MSG_CB_FINAL");
        assertEquals(MsgStatus.DELIVERED, after.getStatus(), "终态 30 已送达绝不得被晚到的失败回执覆盖");
        assertNull(after.getFailReason());
    }

    @Test
    void shouldClearErrorCodeAndBackfillVendorCodeOnDeliveryConfirmation() throws Exception {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_CB_BACKFILL")
                .bizId("BIZ_CB_BACKFILL")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("验证码 123456")
                .status(MsgStatus.UNKNOWN)
                .errorCode(ErrorCode.VENDOR_TIMEOUT.getCode())
                .failReason("读超时")
                .manualReview(1)
                .build());

        String body = """
                {
                  "vendorCode": "VENDOR_A",
                  "messageId": "MSG_CB_BACKFILL",
                  "vendorMsgId": "VA_BACKFILL_1",
                  "delivered": true
                }
                """;
        mockMvc.perform(post("/api/v1/callback/sms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        MsgRecord updated = msgRecordMapper.selectByMessageId("MSG_CB_BACKFILL");
        assertEquals(MsgStatus.DELIVERED, updated.getStatus());
        assertEquals("VENDOR_A", updated.getVendorCode());
        assertEquals("VA_BACKFILL_1", updated.getVendorMsgId());
        assertNull(updated.getErrorCode());
        assertNull(updated.getFailReason());
        assertEquals(0, updated.getManualReview());
    }

    private void insertRecord(String messageId, String bizId, String vendorMsgId, int status) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .receiver("13800138000")
                .renderedContent("您的登录验证码是 123456，5分钟内有效。")
                .vendorCode("VENDOR_A")
                .vendorMsgId(vendorMsgId)
                .status(status)
                .build());
    }
}
