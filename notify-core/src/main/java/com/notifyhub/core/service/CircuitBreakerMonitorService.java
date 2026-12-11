package com.notifyhub.core.service;

import com.notifyhub.core.model.dto.CircuitBreakerStatusResp;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;

/**
 * 熔断器实时状态查询服务：直接读取 Resilience4j {@link CircuitBreakerRegistry} 汇总各实例状态与滑动窗口统计，
 * 并监听各熔断器状态机跳变输出观测日志。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CircuitBreakerMonitorService {

    private final CircuitBreakerRegistry circuitBreakerRegistry;

    /**
     * 订阅已注册与后续新增熔断器的状态流转事件（CLOSED ↔ OPEN ↔ HALF_OPEN），便于排障与演练观测。
     */
    @PostConstruct
    void registerStateTransitionLogging() {
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(this::attachStateTransitionLogger);
        circuitBreakerRegistry.getEventPublisher()
                .onEntryAdded(event -> attachStateTransitionLogger(event.getAddedEntry()));
    }

    private void attachStateTransitionLogger(CircuitBreaker circuitBreaker) {
        circuitBreaker.getEventPublisher().onStateTransition(event ->
                log.warn("[CIRCUIT-BREAKER] 熔断器状态流转: name={}, transition={}",
                        event.getCircuitBreakerName(), event.getStateTransition()));
    }

    /**
     * 获取当前注册表中所有熔断器的实时状态面板（按名称字典序稳定排序）。
     */
    public List<CircuitBreakerStatusResp> listCircuitBreakerStatuses() {
        return circuitBreakerRegistry.getAllCircuitBreakers().stream()
                .sorted(Comparator.comparing(CircuitBreaker::getName))
                .map(this::toStatusResp)
                .toList();
    }

    private CircuitBreakerStatusResp toStatusResp(CircuitBreaker circuitBreaker) {
        CircuitBreaker.Metrics metrics = circuitBreaker.getMetrics();
        CircuitBreakerConfig config = circuitBreaker.getCircuitBreakerConfig();
        return CircuitBreakerStatusResp.builder()
                .name(circuitBreaker.getName())
                .state(circuitBreaker.getState().name())
                .failureRate(metrics.getFailureRate())
                .slowCallRate(metrics.getSlowCallRate())
                .bufferedCalls(metrics.getNumberOfBufferedCalls())
                .successfulCalls(metrics.getNumberOfSuccessfulCalls())
                .failedCalls(metrics.getNumberOfFailedCalls())
                .slowCalls(metrics.getNumberOfSlowCalls())
                .slowSuccessfulCalls(metrics.getNumberOfSlowSuccessfulCalls())
                .slowFailedCalls(metrics.getNumberOfSlowFailedCalls())
                .notPermittedCalls(metrics.getNumberOfNotPermittedCalls())
                .slidingWindowType(config.getSlidingWindowType().name())
                .slidingWindowSize(config.getSlidingWindowSize())
                .minimumNumberOfCalls(config.getMinimumNumberOfCalls())
                .failureRateThreshold(config.getFailureRateThreshold())
                .slowCallRateThreshold(config.getSlowCallRateThreshold())
                .slowCallDurationThresholdMs(config.getSlowCallDurationThreshold().toMillis())
                .permittedNumberOfCallsInHalfOpenState(config.getPermittedNumberOfCallsInHalfOpenState())
                .build();
    }
}
