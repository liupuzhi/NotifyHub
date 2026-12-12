package com.notifyhub.mock.service;

import com.notifyhub.mock.config.MockVendorProperties;
import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.VendorConfigSnapshot;
import com.notifyhub.mock.model.VendorRuntimeState;
import com.notifyhub.mock.model.dto.MockCallbackReplayAttemptResp;
import com.notifyhub.mock.model.dto.MockCallbackReq;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MockCallbackDispatcherTest {

    private static final String CALLBACK_URL = "http://localhost:8080/api/v1/callback/sms";

    private MockRestServiceServer mockServer;
    private ScheduledExecutorService scheduler;
    private ExecutorService executor;
    private VendorIdempotencyStore idempotencyStore;
    private AtomicReference<Double> randomValue;
    private MockCallbackDispatcher dispatcher;
    private VendorRuntimeState state;

    @BeforeEach
    void setUp() {
        MockVendorProperties properties = new MockVendorProperties();
        properties.setCallbackUrl(CALLBACK_URL);

        RestClient.Builder builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
        scheduler = Executors.newSingleThreadScheduledExecutor();
        executor = Executors.newSingleThreadExecutor();
        idempotencyStore = Mockito.mock(VendorIdempotencyStore.class);
        randomValue = new AtomicReference<>(0.5);

        dispatcher = new MockCallbackDispatcher(
                properties,
                builder.build(),
                scheduler,
                executor,
                idempotencyStore,
                randomValue::get
        );
        state = new VendorRuntimeState(
                MockVendorType.VENDOR_A,
                new VendorConfigSnapshot(0L, 0.0, 200L, 0.0)
        );
    }

    @AfterEach
    void tearDown() {
        scheduler.shutdownNow();
        executor.shutdownNow();
    }

    @Test
    void shouldSendDeliveredCallbackWhenCallbackFailRateNotTriggered() {
        mockServer.expect(requestTo(CALLBACK_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.vendorCode").value("VENDOR_A"))
                .andExpect(jsonPath("$.messageId").value("MSG_CB_OK"))
                .andExpect(jsonPath("$.vendorMsgId").value("VA_1001"))
                .andExpect(jsonPath("$.delivered").value(true))
                .andExpect(jsonPath("$.failReason").value(nullValue()))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"success\"}", MediaType.APPLICATION_JSON));

        dispatcher.sendCallback(state, "MSG_CB_OK", "VA_1001", 0.0);

        mockServer.verify();
        Mockito.verify(idempotencyStore).recordDeliveryResult(MockVendorType.VENDOR_A, "MSG_CB_OK", true, null);
        assertEquals(1, state.getCallbackDeliveredCount());
        assertEquals(0, state.getCallbackUndeliveredCount());
        assertEquals(0, state.getCallbackErrorCount());
    }

    @Test
    void shouldSendUndeliveredCallbackWhenCallbackFailRateTriggered() {
        randomValue.set(0.1);
        mockServer.expect(requestTo(CALLBACK_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messageId").value("MSG_CB_FAIL"))
                .andExpect(jsonPath("$.vendorMsgId").value("VA_1002"))
                .andExpect(jsonPath("$.delivered").value(false))
                .andExpect(jsonPath("$.failReason").isNotEmpty())
                .andRespond(withSuccess("{\"code\":0,\"message\":\"success\"}", MediaType.APPLICATION_JSON));

        dispatcher.sendCallback(state, "MSG_CB_FAIL", "VA_1002", 0.5);

        mockServer.verify();
        assertEquals(0, state.getCallbackDeliveredCount());
        assertEquals(1, state.getCallbackUndeliveredCount());
        assertEquals(0, state.getCallbackErrorCount());
    }

    @Test
    void shouldCountCallbackErrorWithoutThrowingOnHttpFailure() {
        mockServer.expect(requestTo(CALLBACK_URL))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        dispatcher.sendCallback(state, "MSG_CB_ERR", "VA_1003", 0.0);

        mockServer.verify();
        // 即使 HTTP 推送失败（中台宕机），投递终态也已先落盘，保证中台恢复后可通过主动查单收敛
        Mockito.verify(idempotencyStore).recordDeliveryResult(MockVendorType.VENDOR_A, "MSG_CB_ERR", true, null);
        assertEquals(0, state.getCallbackDeliveredCount());
        assertEquals(1, state.getCallbackErrorCount());
    }

    @Test
    void shouldScheduleDelayedCallbackAsynchronously() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        mockServer.expect(requestTo(CALLBACK_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messageId").value("MSG_ASYNC"))
                .andExpect(jsonPath("$.vendorMsgId").value("VA_1004"))
                .andRespond(request -> {
                    latch.countDown();
                    return withSuccess("{\"code\":0}", MediaType.APPLICATION_JSON).createResponse(request);
                });

        VendorConfigSnapshot delayedConfig = new VendorConfigSnapshot(0L, 0.0, 30L, 0.0);
        dispatcher.scheduleCallback(state, "MSG_ASYNC", "VA_1004", delayedConfig);

        assertTrue(latch.await(2, TimeUnit.SECONDS), "异步回调未在预期时间内触发");
        mockServer.verify();
    }

    @Test
    void shouldReplayCallbacksSequentiallyAndContinueAfterHttpFailureWithoutMutatingStore() {
        mockServer.expect(requestTo(CALLBACK_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.status").value(30))
                .andExpect(jsonPath("$.delivered").value(true))
                .andExpect(jsonPath("$.failReason").value(nullValue()))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"success\"}", MediaType.APPLICATION_JSON));

        mockServer.expect(requestTo(CALLBACK_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.status").value(40))
                .andExpect(jsonPath("$.delivered").value(false))
                .andExpect(jsonPath("$.failReason").value("干扰失败"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":5000,\"message\":\"mock error\"}"));

        mockServer.expect(requestTo(CALLBACK_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.status").value(20))
                .andExpect(jsonPath("$.delivered").value(false))
                .andExpect(jsonPath("$.failReason").value(nullValue()))
                .andRespond(withSuccess("{\"code\":0,\"message\":\"success\"}", MediaType.APPLICATION_JSON));

        List<MockCallbackReq> payloads = List.of(
                MockCallbackReq.builder().vendorCode("VENDOR_A").messageId("MSG_RP_1").vendorMsgId("VA_1")
                        .delivered(true).status(30).build(),
                MockCallbackReq.builder().vendorCode("VENDOR_A").messageId("MSG_RP_1").vendorMsgId("VA_1")
                        .delivered(false).failReason("干扰失败").status(40).build(),
                MockCallbackReq.builder().vendorCode("VENDOR_A").messageId("MSG_RP_1").vendorMsgId("VA_1")
                        .delivered(false).status(20).build()
        );

        long startNs = System.nanoTime();
        List<MockCallbackReplayAttemptResp> results = dispatcher.replayCallbacks(payloads, false, 15L);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        mockServer.verify();
        Mockito.verifyNoInteractions(idempotencyStore);
        assertEquals(3, results.size());
        assertTrue(elapsedMs >= 20L, "3次重放间隔15ms应至少耗时20ms，实际=" + elapsedMs);

        assertEquals(1, results.get(0).sequence());
        assertEquals(30, results.get(0).status());
        assertTrue(results.get(0).httpSuccess());
        assertEquals(200, results.get(0).httpStatus());
        assertNull(results.get(0).errorMessage());

        assertEquals(2, results.get(1).sequence());
        assertEquals(40, results.get(1).status());
        assertFalse(results.get(1).httpSuccess());
        assertEquals(500, results.get(1).httpStatus());
        assertEquals("{\"code\":5000,\"message\":\"mock error\"}", results.get(1).responseBody());
        assertNotNull(results.get(1).errorMessage());

        assertEquals(3, results.get(2).sequence());
        assertEquals(20, results.get(2).status());
        assertTrue(results.get(2).httpSuccess());
        assertEquals(200, results.get(2).httpStatus());
    }

    @Test
    void shouldReplayCallbacksConcurrentlyAndPreserveSequenceOrder() {
        RestClient.Builder concurrentBuilder = RestClient.builder();
        MockRestServiceServer concurrentServer = MockRestServiceServer.bindTo(concurrentBuilder)
                .ignoreExpectOrder(true)
                .build();
        ExecutorService multiPool = Executors.newFixedThreadPool(4);
        try {
            MockVendorProperties props = new MockVendorProperties();
            props.setCallbackUrl(CALLBACK_URL);
            MockCallbackDispatcher concurrentDispatcher = new MockCallbackDispatcher(
                    props,
                    concurrentBuilder.build(),
                    scheduler,
                    multiPool,
                    idempotencyStore,
                    randomValue::get
            );

            concurrentServer.expect(ExpectedCount.times(4), requestTo(CALLBACK_URL))
                    .andExpect(method(HttpMethod.POST))
                    .andRespond(withSuccess("{\"code\":0}", MediaType.APPLICATION_JSON));

            List<MockCallbackReq> payloads = List.of(
                    MockCallbackReq.builder().vendorCode("VENDOR_A").messageId("MSG_C").vendorMsgId("VA_C")
                            .delivered(true).status(30).build(),
                    MockCallbackReq.builder().vendorCode("VENDOR_A").messageId("MSG_C").vendorMsgId("VA_C")
                            .delivered(false).failReason("err").status(40).build(),
                    MockCallbackReq.builder().vendorCode("VENDOR_A").messageId("MSG_C").vendorMsgId("VA_C")
                            .delivered(false).status(20).build(),
                    MockCallbackReq.builder().vendorCode("VENDOR_A").messageId("MSG_C").vendorMsgId("VA_C")
                            .delivered(true).status(30).build()
            );

            List<MockCallbackReplayAttemptResp> results = concurrentDispatcher.replayCallbacks(payloads, true, 0L);

            concurrentServer.verify();
            assertEquals(4, results.size());
            assertEquals(List.of(1, 2, 3, 4), results.stream().map(MockCallbackReplayAttemptResp::sequence).toList());
            assertEquals(List.of(30, 40, 20, 30), results.stream().map(MockCallbackReplayAttemptResp::status).toList());
            assertTrue(results.stream().allMatch(MockCallbackReplayAttemptResp::httpSuccess));
        } finally {
            multiPool.shutdownNow();
        }
    }
}
