package com.notifyhub.mock.service;

import com.notifyhub.mock.common.MockVendorException;
import com.notifyhub.mock.config.MockVendorProperties;
import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.VendorConfigSnapshot;
import com.notifyhub.mock.model.VendorRuntimeState;
import com.notifyhub.mock.model.dto.MockSendReq;
import com.notifyhub.mock.model.dto.MockSendResp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class MockVendorServiceTest {

    @Mock
    private MockCallbackDispatcher callbackDispatcher;

    private MockVendorProperties properties;
    private AtomicReference<Double> randomValue;
    private MockVendorService mockVendorService;

    @BeforeEach
    void setUp() {
        properties = new MockVendorProperties();
        randomValue = new AtomicReference<>(0.5);
        mockVendorService = new MockVendorService(properties, callbackDispatcher, randomValue::get);
    }

    @Test
    void shouldAcceptVendorARequestGenerateIdAndScheduleCallback() {
        MockSendReq req = MockSendReq.builder()
                .messageId("  MSG_001  ")
                .receiver("13800138000")
                .content("验证码：123456")
                .build();

        MockSendResp resp = mockVendorService.send(MockVendorType.VENDOR_A, req);

        assertNotNull(resp);
        assertNotNull(resp.getVendorMsgId());
        assertTrue(resp.getVendorMsgId().startsWith("VA_"));
        assertTrue(resp.getVendorMsgId().length() <= 64);

        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        assertEquals(1, state.getTotalRequests());
        assertEquals(1, state.getAcceptedCount());
        assertEquals(0, state.getFailedCount());

        verify(callbackDispatcher).scheduleCallback(
                eq(state),
                eq("MSG_001"),
                eq(resp.getVendorMsgId()),
                eq(state.getConfig())
        );
    }

    @Test
    void shouldApplyConfiguredDelayBeforeResponding() {
        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        state.updateConfig(new VendorConfigSnapshot(50L, 0.0, 200L, 0.0));

        long startNs = System.nanoTime();
        mockVendorService.send(MockVendorType.VENDOR_A, new MockSendReq("MSG_DELAY", "13800138000", "hi"));
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertTrue(elapsedMs >= 40L, "预期耗时不少于40ms，实际=" + elapsedMs);
    }

    @Test
    void shouldThrowMockVendorExceptionWhenFailRateTriggered() {
        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        state.updateConfig(new VendorConfigSnapshot(0L, 0.5, 200L, 0.0));
        randomValue.set(0.49);

        MockVendorException ex = assertThrows(MockVendorException.class,
                () -> mockVendorService.send(MockVendorType.VENDOR_A, new MockSendReq("MSG_FAIL", "13800138000", "hi")));

        assertEquals(MockVendorType.VENDOR_A, ex.getVendorType());
        assertEquals(1, state.getTotalRequests());
        assertEquals(0, state.getAcceptedCount());
        assertEquals(1, state.getFailedCount());
        verifyNoInteractions(callbackDispatcher);
    }

    @Test
    void shouldSucceedWhenRandomEqualsFailRateBoundary() {
        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        state.updateConfig(new VendorConfigSnapshot(0L, 0.5, 200L, 0.0));
        randomValue.set(0.5);

        MockSendResp resp = mockVendorService.send(MockVendorType.VENDOR_A,
                new MockSendReq("MSG_BOUNDARY", "13800138000", "hi"));

        assertTrue(resp.getVendorMsgId().startsWith("VA_"));
        assertEquals(1, state.getAcceptedCount());
        assertEquals(0, state.getFailedCount());
    }

    @Test
    void shouldIsolateConfigAndCountersBetweenVendorAAndVendorB() {
        VendorRuntimeState stateA = mockVendorService.getState(MockVendorType.VENDOR_A);
        VendorRuntimeState stateB = mockVendorService.getState(MockVendorType.VENDOR_B);
        stateA.updateConfig(new VendorConfigSnapshot(0L, 1.0, 200L, 0.0));
        stateB.updateConfig(new VendorConfigSnapshot(0L, 0.0, 100L, 0.0));

        MockVendorException exA = assertThrows(MockVendorException.class,
                () -> mockVendorService.send(MockVendorType.VENDOR_A,
                        new MockSendReq("MSG_A_FAIL", "13800138000", "hi")));
        assertEquals(MockVendorType.VENDOR_A, exA.getVendorType());

        MockSendResp respB = mockVendorService.send(MockVendorType.VENDOR_B,
                new MockSendReq("  MSG_B_OK  ", "13900139000", "backup sms"));

        assertNotNull(respB.getVendorMsgId());
        assertTrue(respB.getVendorMsgId().startsWith("VB_"));
        assertTrue(respB.getVendorMsgId().length() <= 64);

        assertEquals(1, stateA.getTotalRequests());
        assertEquals(0, stateA.getAcceptedCount());
        assertEquals(1, stateA.getFailedCount());

        assertEquals(1, stateB.getTotalRequests());
        assertEquals(1, stateB.getAcceptedCount());
        assertEquals(0, stateB.getFailedCount());

        verify(callbackDispatcher).scheduleCallback(
                eq(stateB),
                eq("MSG_B_OK"),
                eq(respB.getVendorMsgId()),
                eq(stateB.getConfig())
        );
    }
}
