package com.notifyhub.mock.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.VendorConfigSnapshot;
import com.notifyhub.mock.model.VendorRuntimeState;
import com.notifyhub.mock.service.MockVendorService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MockVendorControllerTest {

    private static HttpServer callbackServer;
    private static int callbackPort;
    private static final BlockingQueue<String> receivedCallbacks = new LinkedBlockingQueue<>();
    private static final Queue<Integer> forcedCallbackHttpStatuses = new ConcurrentLinkedQueue<>();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MockVendorService mockVendorService;

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) throws IOException {
        if (callbackServer == null) {
            callbackServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            callbackServer.createContext("/api/v1/callback/sms", exchange -> {
                byte[] requestBytes = exchange.getRequestBody().readAllBytes();
                receivedCallbacks.offer(new String(requestBytes, StandardCharsets.UTF_8));
                Integer forcedStatus = forcedCallbackHttpStatuses.poll();
                int responseStatus = forcedStatus != null ? forcedStatus : 200;
                byte[] responseBytes = (responseStatus >= 200 && responseStatus < 300
                        ? "{\"code\":0,\"message\":\"success\"}"
                        : "{\"code\":5000,\"message\":\"forced callback error\"}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(responseStatus, responseBytes.length);
                exchange.getResponseBody().write(responseBytes);
                exchange.close();
            });
            callbackServer.start();
            callbackPort = callbackServer.getAddress().getPort();
        }
        registry.add("mock.callback-url", () -> "http://127.0.0.1:" + callbackPort + "/api/v1/callback/sms");
        registry.add("mock.vendor-a.callback-delay-ms", () -> "20");
        registry.add("mock.vendor-b.callback-delay-ms", () -> "20");
    }

    @AfterAll
    static void stopCallbackServer() {
        if (callbackServer != null) {
            callbackServer.stop(0);
            callbackServer = null;
        }
    }

    @BeforeEach
    void resetState() {
        receivedCallbacks.clear();
        forcedCallbackHttpStatuses.clear();
        mockVendorService.resetIdempotency();
        for (MockVendorType vendorType : MockVendorType.values()) {
            mockVendorService.getState(vendorType)
                    .updateConfig(new VendorConfigSnapshot(0L, 0.0, 20L, 0.0));
        }
    }

    @Test
    void shouldReturnVendorMsgIdAndTriggerAsyncDeliveredCallback() throws Exception {
        assertVendorSendAndDeliveredCallback("/mock/vendor-a/send", "MSG_IT_001", "VA_");
    }

    @Test
    void shouldReturnVendorBMsgIdAndTriggerAsyncDeliveredCallback() throws Exception {
        assertVendorSendAndDeliveredCallback("/mock/vendor-b/send", "MSG_IT_B_001", "VB_");
    }

    @Test
    void shouldIsolateVendorBFromVendorAFailureAndSupportVendorBErrorInjection() throws Exception {
        mockVendorService.getState(MockVendorType.VENDOR_A)
                .updateConfig(new VendorConfigSnapshot(0L, 1.0, 20L, 0.0));

        mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "messageId": "MSG_IT_ISOLATION_A",
                                  "receiver": "13800138000",
                                  "content": "主通道失败"
                                }
                                """))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.vendorCode").value("VENDOR_A"));

        assertVendorSendAndDeliveredCallback("/mock/vendor-b/send", "MSG_IT_ISOLATION_B", "VB_");

        receivedCallbacks.clear();
        mockVendorService.getState(MockVendorType.VENDOR_B)
                .updateConfig(new VendorConfigSnapshot(0L, 1.0, 20L, 0.0));

        mockMvc.perform(post("/mock/vendor-b/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "messageId": "MSG_IT_B_500",
                                  "receiver": "13800138000",
                                  "content": "备用通道失败"
                                }
                                """))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.vendorCode").value("VENDOR_B"));

        Thread.sleep(60L);
        assertTrue(receivedCallbacks.isEmpty(), "VENDOR_B HTTP 500 拒单后不应发送异步回调");
    }

    private void assertVendorSendAndDeliveredCallback(String endpoint,
                                                      String messageId,
                                                      String expectedPrefix) throws Exception {
        String body = String.format("""
                {
                  "messageId": "%s",
                  "receiver": "13800138000",
                  "content": "您的登录验证码是 123456，5分钟内有效。"
                }
                """, messageId);

        MvcResult result = mockMvc.perform(post(endpoint)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.vendorMsgId").isNotEmpty())
                .andReturn();

        JsonNode respNode = objectMapper.readTree(result.getResponse().getContentAsString());
        String vendorMsgId = respNode.path("vendorMsgId").asText();
        assertTrue(vendorMsgId.startsWith(expectedPrefix));

        String callbackBody = receivedCallbacks.poll(3, TimeUnit.SECONDS);
        assertNotNull(callbackBody, "未收到预期的异步回执回调");

        JsonNode callbackNode = objectMapper.readTree(callbackBody);
        assertEquals(messageId, callbackNode.path("messageId").asText());
        assertEquals(vendorMsgId, callbackNode.path("vendorMsgId").asText());
        assertTrue(callbackNode.path("delivered").asBoolean());
        assertTrue(callbackNode.path("failReason").isNull());
    }

    @Test
    void shouldReturnHttp500AndSkipCallbackWhenFailRateIsOne() throws Exception {
        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        state.updateConfig(new VendorConfigSnapshot(0L, 1.0, 20L, 0.0));

        String body = """
                {
                  "messageId": "MSG_IT_500",
                  "receiver": "13800138000",
                  "content": "测试失败注入"
                }
                """;

        mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.vendorCode").value("VENDOR_A"));

        Thread.sleep(60L);
        assertTrue(receivedCallbacks.isEmpty(), "HTTP 500 拒单后不应发送异步回调");
    }

    @Test
    void shouldDeliverFailureCallbackWhenCallbackFailRateIsOne() throws Exception {
        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        state.updateConfig(new VendorConfigSnapshot(0L, 0.0, 10L, 1.0));

        String body = """
                {
                  "messageId": "MSG_IT_CB_FAIL",
                  "receiver": "13800138000",
                  "content": "测试回执失败注入"
                }
                """;

        MvcResult result = mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();

        String vendorMsgId = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("vendorMsgId")
                .asText();

        String callbackBody = receivedCallbacks.poll(3, TimeUnit.SECONDS);
        assertNotNull(callbackBody, "未收到预期的异步回执回调");

        JsonNode callbackNode = objectMapper.readTree(callbackBody);
        assertEquals("MSG_IT_CB_FAIL", callbackNode.path("messageId").asText());
        assertEquals(vendorMsgId, callbackNode.path("vendorMsgId").asText());
        assertFalse(callbackNode.path("delivered").asBoolean());
        assertFalse(callbackNode.path("failReason").asText("").isBlank());
    }

    @Test
    void shouldReturnBadRequestWhenJsonIsMalformed() throws Exception {
        mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad-json"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void shouldUpdateConfigDynamicallyAndReturnStatsAcrossVendors() throws Exception {
        MvcResult baselineResult = mockMvc.perform(post("/mock/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updatedVendor").doesNotExist())
                .andReturn();
        JsonNode baseline = objectMapper.readTree(baselineResult.getResponse().getContentAsString()).path("vendors");
        long beforeATotal = baseline.path("VENDOR_A").path("stats").path("totalRequests").asLong();
        long beforeAFailed = baseline.path("VENDOR_A").path("stats").path("failedCount").asLong();
        long beforeBTotal = baseline.path("VENDOR_B").path("stats").path("totalRequests").asLong();
        long beforeBAccepted = baseline.path("VENDOR_B").path("stats").path("acceptedCount").asLong();
        long beforeBDelivered = baseline.path("VENDOR_B").path("stats").path("callbackDeliveredCount").asLong();

        mockMvc.perform(post("/mock/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "vendorCode": "VENDOR_A",
                                  "delayMs": 15,
                                  "failRate": 1.0
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updatedVendor").value("VENDOR_A"))
                .andExpect(jsonPath("$.vendors.VENDOR_A.config.delayMs").value(15))
                .andExpect(jsonPath("$.vendors.VENDOR_A.config.failRate").value(1.0))
                .andExpect(jsonPath("$.vendors.VENDOR_A.config.callbackDelayMs").value(20))
                .andExpect(jsonPath("$.vendors.VENDOR_A.config.callbackFailRate").value(0.0));

        mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "messageId": "MSG_CFG_A_FAIL",
                                  "receiver": "13800138000",
                                  "content": "动态故障测试"
                                }
                                """))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.vendorCode").value("VENDOR_A"));

        assertVendorSendAndDeliveredCallback("/mock/vendor-b/send", "MSG_CFG_B_OK", "VB_");

        MvcResult pollResult = mockMvc.perform(post("/mock/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updatedVendor").doesNotExist())
                .andReturn();

        JsonNode after = objectMapper.readTree(pollResult.getResponse().getContentAsString()).path("vendors");
        assertEquals(1L, after.path("VENDOR_A").path("stats").path("totalRequests").asLong() - beforeATotal);
        assertEquals(1L, after.path("VENDOR_A").path("stats").path("failedCount").asLong() - beforeAFailed);
        assertEquals(1L, after.path("VENDOR_B").path("stats").path("totalRequests").asLong() - beforeBTotal);
        assertEquals(1L, after.path("VENDOR_B").path("stats").path("acceptedCount").asLong() - beforeBAccepted);

        long deliveredDelta = 0L;
        for (int attempt = 0; attempt < 50; attempt++) {
            JsonNode snapshot = objectMapper.readTree(mockMvc.perform(post("/mock/config"))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString()).path("vendors");
            deliveredDelta = snapshot.path("VENDOR_B").path("stats").path("callbackDeliveredCount").asLong() - beforeBDelivered;
            if (deliveredDelta == 1L) {
                break;
            }
            Thread.sleep(20L);
        }
        assertEquals(1L, deliveredDelta);
    }

    @Test
    void shouldReuseVendorMsgIdAndSkipCallbackOnDuplicateMessageId() throws Exception {
        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        long beforeAccepted = state.getAcceptedCount();
        long beforeSuppressed = state.getDuplicateSuppressedCount();

        String body = """
                {
                  "messageId": "MSG_IDEM_DUP",
                  "receiver": "13800138000",
                  "content": "重复投递测试"
                }
                """;

        String first = objectMapper.readTree(mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString()).path("vendorMsgId").asText();

        String callbackBody = receivedCallbacks.poll(3, TimeUnit.SECONDS);
        assertNotNull(callbackBody, "首次受理应触发异步回执");

        String second = objectMapper.readTree(mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString()).path("vendorMsgId").asText();

        assertEquals(first, second, "重复请求必须复用同一外部流水号");
        Thread.sleep(80L);
        assertTrue(receivedCallbacks.isEmpty(), "重复请求不得再次调度回执");

        assertEquals(beforeAccepted + 1, state.getAcceptedCount(), "供应商只应真正受理一次");
        assertEquals(beforeSuppressed + 1, state.getDuplicateSuppressedCount());
    }

    @Test
    void shouldReturnConflictWhenSameMessageIdCarriesDifferentContent() throws Exception {
        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        long beforeAccepted = state.getAcceptedCount();

        mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "messageId": "MSG_IDEM_CONFLICT",
                                  "receiver": "13800138000",
                                  "content": "原始文案"
                                }
                                """))
                .andExpect(status().isOk());
        receivedCallbacks.poll(3, TimeUnit.SECONDS);

        mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "messageId": "MSG_IDEM_CONFLICT",
                                  "receiver": "13800138000",
                                  "content": "被篡改的文案"
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.messageId").value("MSG_IDEM_CONFLICT"));

        assertEquals(beforeAccepted + 1, state.getAcceptedCount(), "冲突请求不得产生新的受理");
    }

    @Test
    void shouldAllowResendAfterFailureReleasesClaim() throws Exception {
        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        long beforeAccepted = state.getAcceptedCount();
        long beforeFailed = state.getFailedCount();
        long beforeSuppressed = state.getDuplicateSuppressedCount();

        state.updateConfig(new VendorConfigSnapshot(0L, 1.0, 20L, 0.0));

        String body = """
                {
                  "messageId": "MSG_IDEM_RETRY",
                  "receiver": "13800138000",
                  "content": "失败后重试"
                }
                """;

        mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isInternalServerError());

        state.updateConfig(new VendorConfigSnapshot(0L, 0.0, 20L, 0.0));

        String vendorMsgId = objectMapper.readTree(mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString()).path("vendorMsgId").asText();

        assertTrue(vendorMsgId.startsWith("VA_"));
        assertEquals(beforeFailed + 1, state.getFailedCount());
        assertEquals(beforeAccepted + 1, state.getAcceptedCount(), "失败释放抢占后重试应真正受理");
        assertEquals(beforeSuppressed, state.getDuplicateSuppressedCount(), "失败重试不属于重复抑制");
    }

    @Test
    void shouldReturnBadRequestWhenConfigRequestIsInvalid() throws Exception {
        mockMvc.perform(post("/mock/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vendorCode\":\"VENDOR_C\",\"delayMs\":10}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        mockMvc.perform(post("/mock/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delayMs\":100}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        mockMvc.perform(post("/mock/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vendorCode\":\"VENDOR_A\",\"failRate\":1.2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        mockMvc.perform(post("/mock/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vendorCode\":\"VENDOR_B\",\"delayMs\":-5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    void shouldExposeActiveQueryApiAcrossNotFoundPendingDeliveredAndFailed() throws Exception {
        // 1. 未知单号返回 NOT_FOUND
        mockMvc.perform(get("/mock/vendor-a/messages/{messageId}", "MSG_QUERY_NONE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.vendorCode").value("VENDOR_A"))
                .andExpect(jsonPath("$.deliveryStatus").value("NOT_FOUND"));

        // 2. 回调尚未触发时查询返回 PENDING
        mockVendorService.getState(MockVendorType.VENDOR_A)
                .updateConfig(new VendorConfigSnapshot(0L, 0.0, 5000L, 0.0));
        mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "messageId": "MSG_QUERY_PENDING",
                                  "receiver": "13800138000",
                                  "content": "延迟回调查询测试"
                                }
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(get("/mock/vendor-a/messages/{messageId}", "MSG_QUERY_PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryStatus").value("PENDING"))
                .andExpect(jsonPath("$.vendorMsgId").isNotEmpty());

        // 3. 回调送达后查询返回 DELIVERED
        mockVendorService.getState(MockVendorType.VENDOR_A)
                .updateConfig(new VendorConfigSnapshot(0L, 0.0, 10L, 0.0));
        mockMvc.perform(post("/mock/vendor-a/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "messageId": "MSG_QUERY_OK",
                                  "receiver": "13800138000",
                                  "content": "送达查单测试"
                                }
                                """))
                .andExpect(status().isOk());
        assertNotNull(awaitCallbackFor("MSG_QUERY_OK"));

        mockMvc.perform(get("/mock/vendor-a/messages/{messageId}", "MSG_QUERY_OK"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryStatus").value("DELIVERED"))
                .andExpect(jsonPath("$.vendorMsgId").isNotEmpty());

        // 4. 投递失败后 VENDOR_B 查询返回 FAILED 及原因
        mockVendorService.getState(MockVendorType.VENDOR_B)
                .updateConfig(new VendorConfigSnapshot(0L, 0.0, 10L, 1.0));
        mockMvc.perform(post("/mock/vendor-b/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "messageId": "MSG_QUERY_FAIL_B",
                                  "receiver": "13800138000",
                                  "content": "失败查单测试"
                                }
                                """))
                .andExpect(status().isOk());
        assertNotNull(awaitCallbackFor("MSG_QUERY_FAIL_B"));

        mockMvc.perform(get("/mock/vendor-b/messages/{messageId}", "MSG_QUERY_FAIL_B"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.vendorCode").value("VENDOR_B"))
                .andExpect(jsonPath("$.deliveryStatus").value("FAILED"))
                .andExpect(jsonPath("$.failReason").isNotEmpty());
    }

    @Test
    void shouldReplayMixedStatusCallbacksInOrderWithoutMutatingVendorStats() throws Exception {
        VendorRuntimeState stateA = mockVendorService.getState(MockVendorType.VENDOR_A);
        long beforeDelivered = stateA.getCallbackDeliveredCount();
        long beforeUndelivered = stateA.getCallbackUndeliveredCount();
        long beforeErrors = stateA.getCallbackErrorCount();

        mockMvc.perform(post("/mock/callback/replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "vendorCode": "VENDOR_A",
                                  "messageId": "MSG_REPLAY_MIX",
                                  "vendorMsgId": "VA_REPLAY_001",
                                  "statuses": [30, 40, 20, 40, 30],
                                  "failReason": "乱序失败干扰"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.vendorCode").value("VENDOR_A"))
                .andExpect(jsonPath("$.messageId").value("MSG_REPLAY_MIX"))
                .andExpect(jsonPath("$.vendorMsgId").value("VA_REPLAY_001"))
                .andExpect(jsonPath("$.concurrent").value(false))
                .andExpect(jsonPath("$.requestedCount").value(5))
                .andExpect(jsonPath("$.successCount").value(5))
                .andExpect(jsonPath("$.failedCount").value(0))
                .andExpect(jsonPath("$.attempts.length()").value(5))
                .andExpect(jsonPath("$.attempts[0].status").value(30))
                .andExpect(jsonPath("$.attempts[1].status").value(40))
                .andExpect(jsonPath("$.attempts[2].status").value(20))
                .andExpect(jsonPath("$.attempts[3].status").value(40))
                .andExpect(jsonPath("$.attempts[4].status").value(30));

        List<JsonNode> callbacks = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String raw = receivedCallbacks.poll(2, TimeUnit.SECONDS);
            assertNotNull(raw, "第 " + (i + 1) + " 次重放回调未送达");
            callbacks.add(objectMapper.readTree(raw));
        }

        assertEquals(List.of(30, 40, 20, 40, 30),
                callbacks.stream().map(n -> n.path("status").asInt()).toList());
        assertEquals(List.of(true, false, false, false, true),
                callbacks.stream().map(n -> n.path("delivered").asBoolean()).toList());
        assertTrue(callbacks.get(0).path("failReason").isNull());
        assertEquals("乱序失败干扰", callbacks.get(1).path("failReason").asText());
        assertTrue(callbacks.get(2).path("failReason").isNull());

        // 手动重放不得污染正常供应商统计与幂等查单状态
        assertEquals(beforeDelivered, stateA.getCallbackDeliveredCount());
        assertEquals(beforeUndelivered, stateA.getCallbackUndeliveredCount());
        assertEquals(beforeErrors, stateA.getCallbackErrorCount());
        mockMvc.perform(get("/mock/vendor-a/messages/{messageId}", "MSG_REPLAY_MIX"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryStatus").value("NOT_FOUND"));
    }

    @Test
    void shouldReplayCallbacksConcurrentlyAndReportPartialHttpFailure() throws Exception {
        forcedCallbackHttpStatuses.add(200);
        forcedCallbackHttpStatuses.add(500);
        forcedCallbackHttpStatuses.add(200);

        mockMvc.perform(post("/mock/callback/replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "messageId": "MSG_REPLAY_CONC",
                                  "vendorMsgId": "VB_REPLAY_CONC",
                                  "count": 3,
                                  "delivered": true,
                                  "concurrent": true
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.vendorCode").value("VENDOR_B"))
                .andExpect(jsonPath("$.concurrent").value(true))
                .andExpect(jsonPath("$.requestedCount").value(3))
                .andExpect(jsonPath("$.successCount").value(2))
                .andExpect(jsonPath("$.failedCount").value(1))
                .andExpect(jsonPath("$.attempts.length()").value(3));

        for (int i = 0; i < 3; i++) {
            String raw = receivedCallbacks.poll(2, TimeUnit.SECONDS);
            assertNotNull(raw, "并发重放回调缺失: index=" + i);
            JsonNode node = objectMapper.readTree(raw);
            assertEquals("VENDOR_B", node.path("vendorCode").asText());
            assertEquals("MSG_REPLAY_CONC", node.path("messageId").asText());
            assertEquals("VB_REPLAY_CONC", node.path("vendorMsgId").asText());
        }
    }

    @Test
    void shouldReturnBadRequestWhenReplayRequestIsInvalid() throws Exception {
        mockMvc.perform(post("/mock/callback/replay"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        mockMvc.perform(post("/mock/callback/replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"count\":3}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        mockMvc.perform(post("/mock/callback/replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messageId\":\"M1\",\"statuses\":[30,99]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        mockMvc.perform(post("/mock/callback/replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messageId\":\"M1\",\"concurrent\":true,\"intervalMs\":100}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    private String awaitCallbackFor(String expectedMessageId) throws Exception {
        long deadline = System.currentTimeMillis() + 3000L;
        while (System.currentTimeMillis() < deadline) {
            long remaining = Math.max(1L, deadline - System.currentTimeMillis());
            String callbackBody = receivedCallbacks.poll(remaining, TimeUnit.MILLISECONDS);
            if (callbackBody == null) {
                return null;
            }
            if (expectedMessageId.equals(objectMapper.readTree(callbackBody).path("messageId").asText())) {
                return callbackBody;
            }
        }
        return null;
    }
}
