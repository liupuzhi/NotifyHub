package com.notifyhub.core.service;

import com.notifyhub.core.model.dto.CircuitBreakerStatusResp;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CircuitBreakerMonitorService} 单元测试。
 */
class CircuitBreakerMonitorServiceTest {

    @Test
    void shouldReturnEmptyListWhenNoCircuitBreakerRegistered() {
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        CircuitBreakerMonitorService service = new CircuitBreakerMonitorService(registry);

        assertTrue(service.listCircuitBreakerStatuses().isEmpty());
    }

    @Test
    void shouldExposeMetricsThresholdsAndSortedOrder() {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(4)
                .minimumNumberOfCalls(4)
                .failureRateThreshold(50.0f)
                .slowCallRateThreshold(50.0f)
                .slowCallDurationThreshold(Duration.ofMillis(500))
                .permittedNumberOfCallsInHalfOpenState(2)
                .build();
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(config);
        CircuitBreaker vendorB = registry.circuitBreaker("vendorB");
        CircuitBreaker vendorA = registry.circuitBreaker("vendorA");

        // vendorA: 1 次快成功、1 次慢成功、2 次失败（含 1 次慢失败）-> 失败率 50%、慢调用比例 50%，触发 OPEN
        vendorA.onSuccess(100, TimeUnit.MILLISECONDS);
        vendorA.onSuccess(600, TimeUnit.MILLISECONDS);
        vendorA.onError(100, TimeUnit.MILLISECONDS, new RuntimeException("fast-fail"));
        vendorA.onError(700, TimeUnit.MILLISECONDS, new RuntimeException("slow-fail"));

        // OPEN 状态下再调用一次，计入 notPermittedCalls
        assertThrows(CallNotPermittedException.class,
                () -> vendorA.executeSupplier(() -> "blocked"));

        // vendorB 仅记录 1 次成功（低于最小调用数 4，比率应为 -1.0）
        vendorB.onSuccess(50, TimeUnit.MILLISECONDS);

        CircuitBreakerMonitorService service = new CircuitBreakerMonitorService(registry);
        List<CircuitBreakerStatusResp> statuses = service.listCircuitBreakerStatuses();

        assertEquals(2, statuses.size());
        assertEquals("vendorA", statuses.get(0).getName());
        assertEquals("vendorB", statuses.get(1).getName());

        CircuitBreakerStatusResp aStatus = statuses.get(0);
        assertEquals("OPEN", aStatus.getState());
        assertEquals(50.0f, aStatus.getFailureRate());
        assertEquals(50.0f, aStatus.getSlowCallRate());
        assertEquals(4, aStatus.getBufferedCalls());
        assertEquals(2, aStatus.getSuccessfulCalls());
        assertEquals(2, aStatus.getFailedCalls());
        assertEquals(2, aStatus.getSlowCalls());
        assertEquals(1, aStatus.getSlowSuccessfulCalls());
        assertEquals(1, aStatus.getSlowFailedCalls());
        assertEquals(1L, aStatus.getNotPermittedCalls());
        assertEquals("COUNT_BASED", aStatus.getSlidingWindowType());
        assertEquals(4, aStatus.getSlidingWindowSize());
        assertEquals(4, aStatus.getMinimumNumberOfCalls());
        assertEquals(50.0f, aStatus.getFailureRateThreshold());
        assertEquals(50.0f, aStatus.getSlowCallRateThreshold());
        assertEquals(500L, aStatus.getSlowCallDurationThresholdMs());
        assertEquals(2, aStatus.getPermittedNumberOfCallsInHalfOpenState());

        CircuitBreakerStatusResp bStatus = statuses.get(1);
        assertEquals("CLOSED", bStatus.getState());
        assertEquals(-1.0f, bStatus.getFailureRate());
        assertEquals(-1.0f, bStatus.getSlowCallRate());
        assertEquals(1, bStatus.getBufferedCalls());
        assertEquals(1, bStatus.getSuccessfulCalls());
        assertEquals(0, bStatus.getFailedCalls());
        assertEquals(0L, bStatus.getNotPermittedCalls());
    }
}
