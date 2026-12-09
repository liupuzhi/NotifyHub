package com.notifyhub.mock.service;

import com.notifyhub.mock.common.MockVendorException;
import com.notifyhub.mock.config.MockVendorProperties;
import com.notifyhub.mock.model.DeliveryStatus;
import com.notifyhub.mock.model.IdempotencyStatus;
import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.VendorConfigSnapshot;
import com.notifyhub.mock.model.VendorRuntimeState;
import com.notifyhub.mock.model.dto.MockConfigReq;
import com.notifyhub.mock.model.dto.MockConfigResp;
import com.notifyhub.mock.model.dto.MockQueryResp;
import com.notifyhub.mock.model.dto.MockSendReq;
import com.notifyhub.mock.model.dto.MockSendResp;
import com.notifyhub.mock.model.dto.VendorStatusResp;
import com.notifyhub.mock.model.entity.VendorIdempotency;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MockVendorServiceTest {

    @Mock
    private MockCallbackDispatcher callbackDispatcher;

    @Mock
    private VendorIdempotencyStore idempotencyStore;

    private MockVendorProperties properties;
    private AtomicReference<Double> randomValue;
    private MockVendorService mockVendorService;

    @BeforeEach
    void setUp() {
        properties = new MockVendorProperties();
        randomValue = new AtomicReference<>(0.5);
        mockVendorService = new MockVendorService(properties, callbackDispatcher, idempotencyStore, randomValue::get);
        // 默认放行，保证原有非幂等用例行为不变
        lenient().when(idempotencyStore.tryClaim(any(), any(), any(), any()))
                .thenReturn(new VendorIdempotencyStore.ClaimResult.Granted());
    }

    @Test
    void shouldReuseExistingVendorMsgIdWhenClaimReportsDuplicate() {
        when(idempotencyStore.tryClaim(eq(MockVendorType.VENDOR_A), eq("MSG_DUP"), any(), any()))
                .thenReturn(new VendorIdempotencyStore.ClaimResult.Duplicate("VA_EXISTING"));

        MockSendResp resp = mockVendorService.send(MockVendorType.VENDOR_A,
                new MockSendReq("MSG_DUP", "13800138000", "验证码：123456"));

        assertEquals("VA_EXISTING", resp.getVendorMsgId());
        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        assertEquals(0, state.getAcceptedCount(), "重复请求不得真正受理");
        assertEquals(1, state.getDuplicateSuppressedCount());
        verifyNoInteractions(callbackDispatcher);
        verify(idempotencyStore, never()).markSucceeded(any(), any(), any());
    }

    @Test
    void shouldBackfillVendorMsgIdAfterSuccessfulSend() {
        MockSendResp resp = mockVendorService.send(MockVendorType.VENDOR_A,
                new MockSendReq("MSG_OK_1", "13800138000", "验证码：123456"));

        verify(idempotencyStore).markSucceeded(MockVendorType.VENDOR_A, "MSG_OK_1", resp.getVendorMsgId());
        verify(idempotencyStore, never()).release(any(), any());
    }

    @Test
    void shouldReleaseClaimWhenVendorFailsSoRetryCanResend() {
        VendorRuntimeState state = mockVendorService.getState(MockVendorType.VENDOR_A);
        state.updateConfig(new VendorConfigSnapshot(0L, 1.0, 200L, 0.0));

        assertThrows(MockVendorException.class, () -> mockVendorService.send(MockVendorType.VENDOR_A,
                new MockSendReq("MSG_FAIL_RELEASE", "13800138000", "hi")));

        verify(idempotencyStore).release(MockVendorType.VENDOR_A, "MSG_FAIL_RELEASE");
        verify(idempotencyStore, never()).markSucceeded(any(), any(), any());
    }

    @Test
    void shouldBypassIdempotencyWhenDisabled() {
        properties.getIdempotency().setEnabled(false);

        MockSendResp first = mockVendorService.send(MockVendorType.VENDOR_A,
                new MockSendReq("MSG_BYPASS", "13800138000", "验证码：123456"));
        MockSendResp second = mockVendorService.send(MockVendorType.VENDOR_A,
                new MockSendReq("MSG_BYPASS", "13800138000", "验证码：123456"));

        assertNotEquals(first.getVendorMsgId(), second.getVendorMsgId());
        verifyNoInteractions(idempotencyStore);
    }

    @Test
    void shouldBypassIdempotencyWhenMessageIdMissing() {
        mockVendorService.send(MockVendorType.VENDOR_A, new MockSendReq("  ", "13800138000", "hi"));

        verifyNoInteractions(idempotencyStore);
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

    @Test
    void shouldPartiallyUpdateVendorConfigAndPreserveUnchangedFields() {
        MockConfigResp resp = mockVendorService.updateOrGetConfig(MockConfigReq.builder()
                .vendorCode("  vendor_a  ")
                .delayMs(500L)
                .failRate(0.8)
                .build());

        assertEquals("VENDOR_A", resp.getUpdatedVendor());
        VendorStatusResp vendorA = resp.getVendors().get("VENDOR_A");
        assertNotNull(vendorA);
        assertEquals(new VendorConfigSnapshot(500L, 0.8, 200L, 0.0), vendorA.getConfig());

        VendorStatusResp vendorB = resp.getVendors().get("VENDOR_B");
        assertNotNull(vendorB);
        assertEquals(new VendorConfigSnapshot(0L, 0.0, 200L, 0.0), vendorB.getConfig());
    }

    @Test
    void shouldReturnCurrentConfigsAndStatsWithoutUpdatingWhenFieldsOmitted() {
        mockVendorService.send(MockVendorType.VENDOR_A, new MockSendReq("MSG_STAT_1", "13800138000", "ok"));
        mockVendorService.updateOrGetConfig(MockConfigReq.builder()
                .vendorCode("VENDOR_A")
                .failRate(1.0)
                .build());
        assertThrows(MockVendorException.class,
                () -> mockVendorService.send(MockVendorType.VENDOR_A, new MockSendReq("MSG_STAT_2", "13800138000", "fail")));

        MockConfigResp queryNullResp = mockVendorService.updateOrGetConfig(null);
        assertNull(queryNullResp.getUpdatedVendor());
        VendorStatusResp vendorA = queryNullResp.getVendors().get("VENDOR_A");
        assertEquals(2, vendorA.getStats().totalRequests());
        assertEquals(1, vendorA.getStats().acceptedCount());
        assertEquals(1, vendorA.getStats().failedCount());

        MockConfigResp queryVendorOnlyResp = mockVendorService.updateOrGetConfig(
                MockConfigReq.builder().vendorCode("VENDOR_B").build());
        assertNull(queryVendorOnlyResp.getUpdatedVendor());
    }

    @Test
    void shouldRejectInvalidConfigWithoutMutatingExistingConfig() {
        VendorConfigSnapshot initial = new VendorConfigSnapshot(100L, 0.2, 200L, 0.1);
        mockVendorService.getState(MockVendorType.VENDOR_A).updateConfig(initial);

        assertThrows(IllegalArgumentException.class, () -> mockVendorService.updateOrGetConfig(
                MockConfigReq.builder().vendorCode("VENDOR_C").delayMs(10L).build()));
        assertThrows(IllegalArgumentException.class, () -> mockVendorService.updateOrGetConfig(
                MockConfigReq.builder().delayMs(10L).build()));
        assertThrows(IllegalArgumentException.class, () -> mockVendorService.updateOrGetConfig(
                MockConfigReq.builder().vendorCode("VENDOR_A").delayMs(-1L).build()));
        assertThrows(IllegalArgumentException.class, () -> mockVendorService.updateOrGetConfig(
                MockConfigReq.builder().vendorCode("VENDOR_A").failRate(1.5).build()));
        assertThrows(IllegalArgumentException.class, () -> mockVendorService.updateOrGetConfig(
                MockConfigReq.builder().vendorCode("VENDOR_A").callbackDelayMs(-10L).build()));
        assertThrows(IllegalArgumentException.class, () -> mockVendorService.updateOrGetConfig(
                MockConfigReq.builder().vendorCode("VENDOR_A").callbackFailRate(-0.1).build()));

        assertEquals(initial, mockVendorService.getState(MockVendorType.VENDOR_A).getConfig());
    }

    @Test
    void shouldNotReleaseIdempotencyLockWhenMarkSucceededThrowsAfterAccept() {
        org.mockito.Mockito.doThrow(new RuntimeException("db timeout"))
                .when(idempotencyStore).markSucceeded(eq(MockVendorType.VENDOR_A), eq("MSG_DB_ERR"), any());

        MockSendResp resp = mockVendorService.send(MockVendorType.VENDOR_A,
                new MockSendReq("MSG_DB_ERR", "13800138000", "验证码：999999"));

        assertNotNull(resp.getVendorMsgId());
        verify(idempotencyStore, never()).release(any(), any());
        verify(callbackDispatcher).scheduleCallback(any(), eq("MSG_DB_ERR"), eq(resp.getVendorMsgId()), any());
    }

    @Test
    void shouldMapQueryStatusForNotFoundPendingDeliveredAndFailed() {
        when(idempotencyStore.findByKey(MockVendorType.VENDOR_A, "MSG_Q_MISS")).thenReturn(null);
        MockQueryResp missing = mockVendorService.queryStatus(MockVendorType.VENDOR_A, "MSG_Q_MISS");
        assertEquals(DeliveryStatus.CODE_NOT_FOUND, missing.getDeliveryStatus());
        assertNull(missing.getVendorMsgId());

        when(idempotencyStore.findByKey(MockVendorType.VENDOR_A, "MSG_Q_INFLIGHT"))
                .thenReturn(VendorIdempotency.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_Q_INFLIGHT")
                        .status(IdempotencyStatus.IN_FLIGHT).deliveryStatus(DeliveryStatus.PENDING).build());
        assertEquals(DeliveryStatus.CODE_PENDING,
                mockVendorService.queryStatus(MockVendorType.VENDOR_A, "MSG_Q_INFLIGHT").getDeliveryStatus());

        when(idempotencyStore.findByKey(MockVendorType.VENDOR_A, "MSG_Q_DELIVERED"))
                .thenReturn(VendorIdempotency.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_Q_DELIVERED").vendorMsgId("VA_Q_1")
                        .status(IdempotencyStatus.SUCCEEDED).deliveryStatus(DeliveryStatus.DELIVERED).build());
        MockQueryResp delivered = mockVendorService.queryStatus(MockVendorType.VENDOR_A, "MSG_Q_DELIVERED");
        assertEquals(DeliveryStatus.CODE_DELIVERED, delivered.getDeliveryStatus());
        assertEquals("VA_Q_1", delivered.getVendorMsgId());

        when(idempotencyStore.findByKey(MockVendorType.VENDOR_A, "MSG_Q_FAILED"))
                .thenReturn(VendorIdempotency.builder()
                        .vendorCode("VENDOR_A").messageId("MSG_Q_FAILED").vendorMsgId("VA_Q_2")
                        .status(IdempotencyStatus.SUCCEEDED).deliveryStatus(DeliveryStatus.FAILED)
                        .failReason("号码停机").build());
        MockQueryResp failed = mockVendorService.queryStatus(MockVendorType.VENDOR_A, "MSG_Q_FAILED");
        assertEquals(DeliveryStatus.CODE_FAILED, failed.getDeliveryStatus());
        assertEquals("号码停机", failed.getFailReason());
    }
}
