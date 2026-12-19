package com.notifyhub.core.service;

import com.notifyhub.core.model.dto.CircuitBreakerStatusResp;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 熔断器实时状态查询服务：直接读取 Resilience4j {@link CircuitBreakerRegistry} 汇总各实例状态与滑动窗口统计，
 * 监听状态机跳变与调用事件以支撑管理台 20 格滑动窗口点阵与 OPEN 冷却倒计时。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CircuitBreakerMonitorService {

    private final CircuitBreakerRegistry circuitBreakerRegistry;

    private final Set<String> attachedNames = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Long> openedAtMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Deque<String>> recentOutcomesMap = new ConcurrentHashMap<>();

    /**
     * 订阅已注册与后续新增熔断器的状态流转与调用事件（CLOSED ↔ OPEN ↔ HALF_OPEN）。
     */
    @PostConstruct
    void registerStateTransitionLogging() {
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(this::attachListeners);
        circuitBreakerRegistry.getEventPublisher()
                .onEntryAdded(event -> attachListeners(event.getAddedEntry()));
    }

    private void attachListeners(CircuitBreaker circuitBreaker) {
        String name = circuitBreaker.getName();
        if (!attachedNames.add(name)) {
            return;
        }
        CircuitBreakerConfig config = circuitBreaker.getCircuitBreakerConfig();
        int windowSize = Math.max(1, config.getSlidingWindowSize());
        long slowThresholdMs = config.getSlowCallDurationThreshold().toMillis();

        circuitBreaker.getEventPublisher().onStateTransition(event -> {
            log.warn("[CIRCUIT-BREAKER] 熔断器状态流转: name={}, transition={}",
                    event.getCircuitBreakerName(), event.getStateTransition());
            CircuitBreaker.State toState = event.getStateTransition().getToState();
            if (toState == CircuitBreaker.State.OPEN) {
                openedAtMap.put(name, System.currentTimeMillis());
            } else {
                openedAtMap.remove(name);
            }
            if (toState == CircuitBreaker.State.HALF_OPEN || toState == CircuitBreaker.State.CLOSED) {
                clearOutcomes(name);
            }
        });

        circuitBreaker.getEventPublisher().onReset(event -> {
            openedAtMap.remove(name);
            clearOutcomes(name);
        });

        circuitBreaker.getEventPublisher().onSuccess(event -> {
            boolean slow = event.getElapsedDuration().toMillis() >= slowThresholdMs;
            appendOutcome(name, windowSize, slow ? "SLOW_SUCCESS" : "SUCCESS");
        });

        circuitBreaker.getEventPublisher().onError(event -> {
            boolean slow = event.getElapsedDuration().toMillis() >= slowThresholdMs;
            appendOutcome(name, windowSize, slow ? "SLOW_FAILURE" : "FAILURE");
        });
    }

    private void appendOutcome(String name, int maxSize, String outcome) {
        Deque<String> deque = recentOutcomesMap.computeIfAbsent(name, k -> new ArrayDeque<>(maxSize));
        synchronized (deque) {
            while (deque.size() >= maxSize) {
                deque.pollFirst();
            }
            deque.addLast(outcome);
        }
    }

    private void clearOutcomes(String name) {
        Deque<String> deque = recentOutcomesMap.get(name);
        if (deque != null) {
            synchronized (deque) {
                deque.clear();
            }
        }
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
        CircuitBreaker.State currentState = circuitBreaker.getState();

        long waitDurationMs = 15000L;
        try {
            waitDurationMs = config.getWaitIntervalFunctionInOpenState().apply(1);
        } catch (Exception ignored) {
            // fallback to default
        }

        Long openedAt = currentState == CircuitBreaker.State.OPEN
                ? openedAtMap.get(circuitBreaker.getName())
                : null;

        List<String> outcomes = snapshotOutcomes(circuitBreaker.getName(), metrics);

        return CircuitBreakerStatusResp.builder()
                .name(circuitBreaker.getName())
                .state(currentState.name())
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
                .waitDurationInOpenStateMs(waitDurationMs)
                .openedAtEpochMs(openedAt)
                .recentCallOutcomes(outcomes)
                .build();
    }

    private List<String> snapshotOutcomes(String name, CircuitBreaker.Metrics metrics) {
        Deque<String> deque = recentOutcomesMap.get(name);
        if (deque != null) {
            synchronized (deque) {
                if (!deque.isEmpty() || metrics.getNumberOfBufferedCalls() == 0) {
                    return new ArrayList<>(deque);
                }
            }
        }
        // 兜底：若事件监听器未挂载（如直接 new 的单测），按指标计数合成槽位快照
        int buffered = metrics.getNumberOfBufferedCalls();
        if (buffered <= 0) {
            return List.of();
        }
        List<String> fallback = new ArrayList<>(buffered);
        int fastSuccess = Math.max(0, metrics.getNumberOfSuccessfulCalls() - metrics.getNumberOfSlowSuccessfulCalls());
        int slowSuccess = Math.max(0, metrics.getNumberOfSlowSuccessfulCalls());
        int fastFail = Math.max(0, metrics.getNumberOfFailedCalls() - metrics.getNumberOfSlowFailedCalls());
        int slowFail = Math.max(0, metrics.getNumberOfSlowFailedCalls());
        for (int i = 0; i < fastSuccess; i++) fallback.add("SUCCESS");
        for (int i = 0; i < slowSuccess; i++) fallback.add("SLOW_SUCCESS");
        for (int i = 0; i < fastFail; i++) fallback.add("FAILURE");
        for (int i = 0; i < slowFail; i++) fallback.add("SLOW_FAILURE");
        return fallback;
    }
}
