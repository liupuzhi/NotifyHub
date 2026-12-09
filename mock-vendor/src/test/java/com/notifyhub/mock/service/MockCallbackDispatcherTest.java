package com.notifyhub.mock.service;

import com.notifyhub.mock.config.MockVendorProperties;
import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.VendorConfigSnapshot;
import com.notifyhub.mock.model.VendorRuntimeState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
