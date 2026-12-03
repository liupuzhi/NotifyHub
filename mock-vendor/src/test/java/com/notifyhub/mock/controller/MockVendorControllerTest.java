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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class MockVendorControllerTest {

    private static HttpServer callbackServer;
    private static int callbackPort;
    private static final BlockingQueue<String> receivedCallbacks = new LinkedBlockingQueue<>();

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
                byte[] responseBytes = "{\"code\":0,\"message\":\"success\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, responseBytes.length);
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
}
