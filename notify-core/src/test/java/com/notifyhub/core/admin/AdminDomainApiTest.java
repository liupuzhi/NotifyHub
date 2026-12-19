package com.notifyhub.core.admin;

import com.notifyhub.core.admin.auth.AdminJwtService;
import com.notifyhub.core.client.VendorClient;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.mapper.MsgBatchTaskMapper;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.dto.VendorDeliveryQueryResp;
import com.notifyhub.core.model.entity.MsgBatchTask;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.mq.BatchDispatchProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class AdminDomainApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AdminJwtService adminJwtService;

    @Autowired
    private MsgTemplateMapper msgTemplateMapper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private MsgBatchTaskMapper msgBatchTaskMapper;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @MockitoBean
    private VendorClient vendorClient;

    private String authHeader;

    @BeforeEach
    void setUp() {
        authHeader = "Bearer " + adminJwtService.issueToken("admin").token();
    }

    @AfterEach
    void tearDown() {
        stringRedisTemplate.opsForSet().remove(RedisKeys.blacklistKey("SMS"), "13900001111", "13900002222");
    }

    @Test
    void shouldListAndInspectTemplatesWithExtractedPlaceholders() throws Exception {
        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode("SMS_ADMIN_TEST_01")
                .channelType("SMS")
                .priority(2)
                .ttlSeconds(3600)
                .content("尊敬的${name}，您的订单${orderId}已发货，验证码${code}。")
                .status(1)
                .build());

        mockMvc.perform(get("/api/v1/admin/templates")
                        .header("Authorization", authHeader)
                        .param("keyword", "SMS_ADMIN_TEST_01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].templateCode").value("SMS_ADMIN_TEST_01"))
                .andExpect(jsonPath("$.data.records[0].placeholders[0]").value("name"))
                .andExpect(jsonPath("$.data.records[0].placeholders[1]").value("orderId"))
                .andExpect(jsonPath("$.data.records[0].placeholders[2]").value("code"));

        mockMvc.perform(get("/api/v1/admin/templates/{code}", "SMS_ADMIN_TEST_01")
                        .header("Authorization", authHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.placeholders.length()").value(3));
    }

    @Test
    void shouldQueryMessagesAndReconcileUnknownSmsRecordSafely() throws Exception {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_ADMIN_RECON_45")
                .bizId("BIZ_ADMIN_RECON_45")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138099")
                .renderedContent("验证码 123456")
                .vendorCode("VENDOR_A")
                .status(MsgStatus.UNKNOWN)
                .errorCode(ErrorCode.VENDOR_TIMEOUT.getCode())
                .failReason("读超时")
                .build());

        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_ADMIN_TERM_30")
                .bizId("BIZ_ADMIN_TERM_30")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138099")
                .renderedContent("验证码 654321")
                .vendorCode("VENDOR_A")
                .vendorMsgId("VA_TERM_30")
                .status(MsgStatus.DELIVERED)
                .build());

        // 按 messageId 精确检索
        mockMvc.perform(get("/api/v1/admin/messages")
                        .header("Authorization", authHeader)
                        .param("messageId", "MSG_ADMIN_RECON_45"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].status").value(MsgStatus.UNKNOWN));

        // 终态 30 不允许手动对账
        mockMvc.perform(post("/api/v1/admin/messages/{id}/reconcile", "MSG_ADMIN_TERM_30")
                        .header("Authorization", authHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        // 45 触发手动对账并经 CAS 推进为 30
        when(vendorClient.queryDeliveryStatus(any(), eq("MSG_ADMIN_RECON_45")))
                .thenReturn(VendorDeliveryQueryResp.builder()
                        .vendorCode("VENDOR_A")
                        .messageId("MSG_ADMIN_RECON_45")
                        .vendorMsgId("VA_RECON_45")
                        .deliveryStatus(VendorDeliveryQueryResp.STATUS_DELIVERED)
                        .build());

        mockMvc.perform(post("/api/v1/admin/messages/{id}/reconcile", "MSG_ADMIN_RECON_45")
                        .header("Authorization", authHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.previousStatus").value(MsgStatus.UNKNOWN))
                .andExpect(jsonPath("$.data.currentStatus").value(MsgStatus.DELIVERED))
                .andExpect(jsonPath("$.data.vendorQueryStatus").value("DELIVERED"))
                .andExpect(jsonPath("$.data.updated").value(true));
    }

    @Test
    void shouldAggregateBatchTaskDualStageConvergenceAndDashboardSummary() throws Exception {
        String taskId = "TASK_ADMIN_TEST_001";
        msgBatchTaskMapper.insert(MsgBatchTask.builder()
                .taskId(taskId)
                .templateCode("SMS_LOGIN_OTP")
                .fileName("vip_users.csv")
                .status("COMPLETED")
                .totalLines(5L)
                .validCount(3L)
                .invalidCount(1L)
                .blacklistedCount(1L)
                .dispatchedBatches(1)
                .dispatchedItems(3L)
                .createTime(LocalDateTime.now())
                .build());

        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_BT_1").bizId(taskId + "_1").templateCode("SMS_LOGIN_OTP")
                .channelType("SMS").priority(2).receiver("13800000001").renderedContent("hi 1")
                .vendorCode("VENDOR_A").status(MsgStatus.DELIVERED).build());
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_BT_2").bizId(taskId + "_2").templateCode("SMS_LOGIN_OTP")
                .channelType("SMS").priority(2).receiver("13800000002").renderedContent("hi 2")
                .status(MsgStatus.FAILED).failReason(BatchDispatchProcessor.TASK_CANCELLED_REASON).build());
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_BT_3").bizId(taskId + "_3").templateCode("SMS_LOGIN_OTP")
                .channelType("SMS").priority(2).receiver("13800000003").renderedContent("hi 3")
                .vendorCode("VENDOR_B").status(MsgStatus.VENDOR_ACCEPTED).build());

        mockMvc.perform(get("/api/v1/admin/tasks/{taskId}", taskId)
                        .header("Authorization", authHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.dispatchedItems").value(3))
                .andExpect(jsonPath("$.data.deliveredCount").value(1))
                .andExpect(jsonPath("$.data.cancelledFailedCount").value(1))
                .andExpect(jsonPath("$.data.otherFailedCount").value(0))
                .andExpect(jsonPath("$.data.inFlightCount").value(1))
                .andExpect(jsonPath("$.data.canCancel").value(true));

        // 按 taskIdPrefix 下钻发送流水
        mockMvc.perform(get("/api/v1/admin/messages")
                        .header("Authorization", authHeader)
                        .param("taskIdPrefix", taskId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));

        // 监控概览与熔断器状态
        mockMvc.perform(get("/api/v1/admin/dashboard/summary")
                        .header("Authorization", authHeader)
                        .param("range", "24h"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.range").value("24h"))
                .andExpect(jsonPath("$.data.totalCount").isNumber());

        mockMvc.perform(get("/api/v1/admin/monitor/circuit-breakers")
                        .header("Authorization", authHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].waitDurationInOpenStateMs").value(15000));
    }

    @Test
    void shouldManageBlacklistAndEvaluateRiskRules() throws Exception {
        mockMvc.perform(post("/api/v1/admin/blacklist/batch")
                        .header("Authorization", authHeader)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"channelType":"SMS","receivers":["13900001111","13900002222","bad_phone"]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.addedCount").value(2))
                .andExpect(jsonPath("$.data.invalidCount").value(1));

        mockMvc.perform(get("/api/v1/admin/blacklist")
                        .header("Authorization", authHeader)
                        .param("channelType", "SMS")
                        .param("keyword", "1390000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.skipHighPriority").value(true));

        mockMvc.perform(delete("/api/v1/admin/blacklist")
                        .header("Authorization", authHeader)
                        .param("channelType", "SMS")
                        .param("receiver", "13900001111"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.blacklisted").value(false));

        mockMvc.perform(get("/api/v1/admin/risk/rules")
                        .header("Authorization", authHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.singleSegmentMaxLength").value(70))
                .andExpect(jsonPath("$.data.multiSegmentUnitLength").value(67))
                .andExpect(jsonPath("$.data.maxSmsSegments").value(3))
                .andExpect(jsonPath("$.data.sensitiveWords").isArray());

        mockMvc.perform(post("/api/v1/admin/risk/check")
                        .header("Authorization", authHeader)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"channelType":"SMS","content":"欢迎参加赌博与刷单活动"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.passed").value(false))
                .andExpect(jsonPath("$.data.firstSensitiveWord").value("赌博"))
                .andExpect(jsonPath("$.data.sensitiveHits.length()").value(2));
    }
}
