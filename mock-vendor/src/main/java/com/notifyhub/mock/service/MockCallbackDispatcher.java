package com.notifyhub.mock.service;

import com.notifyhub.mock.common.ProbabilityHelper;
import com.notifyhub.mock.config.MockVendorProperties;
import com.notifyhub.mock.model.VendorConfigSnapshot;
import com.notifyhub.mock.model.VendorRuntimeState;
import com.notifyhub.mock.model.dto.MockCallbackReplayAttemptResp;
import com.notifyhub.mock.model.dto.MockCallbackReq;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.DoubleSupplier;

/**
 * 外部供应商异步回执调度与推送器。
 */
@Slf4j
@Component
public class MockCallbackDispatcher {

    private static final String DEFAULT_CALLBACK_FAIL_REASON = "模拟供应商投递失败: 号码不可达或已停机";

    private final MockVendorProperties properties;
    private final RestClient callbackRestClient;
    private final ScheduledExecutorService callbackScheduler;
    private final ExecutorService callbackExecutor;
    private final VendorIdempotencyStore idempotencyStore;
    private final DoubleSupplier randomSupplier;

    @Autowired
    public MockCallbackDispatcher(MockVendorProperties properties,
                                  RestClient callbackRestClient,
                                  ScheduledExecutorService callbackScheduler,
                                  ExecutorService callbackExecutor,
                                  VendorIdempotencyStore idempotencyStore) {
        this(properties, callbackRestClient, callbackScheduler, callbackExecutor,
                idempotencyStore, () -> ThreadLocalRandom.current().nextDouble());
    }

    MockCallbackDispatcher(MockVendorProperties properties,
                           RestClient callbackRestClient,
                           ScheduledExecutorService callbackScheduler,
                           ExecutorService callbackExecutor,
                           DoubleSupplier randomSupplier) {
        this(properties, callbackRestClient, callbackScheduler, callbackExecutor, null, randomSupplier);
    }

    MockCallbackDispatcher(MockVendorProperties properties,
                           RestClient callbackRestClient,
                           ScheduledExecutorService callbackScheduler,
                           ExecutorService callbackExecutor,
                           VendorIdempotencyStore idempotencyStore,
                           DoubleSupplier randomSupplier) {
        this.properties = properties;
        this.callbackRestClient = callbackRestClient;
        this.callbackScheduler = callbackScheduler;
        this.callbackExecutor = callbackExecutor;
        this.idempotencyStore = idempotencyStore;
        this.randomSupplier = randomSupplier;
    }

    /**
     * 按配置的回调延迟调度后台线程池异步推送短信回执到 notify-core。
     */
    public void scheduleCallback(VendorRuntimeState state,
                                 String messageId,
                                 String vendorMsgId,
                                 VendorConfigSnapshot config) {
        Runnable dispatchTask = () -> sendCallback(state, messageId, vendorMsgId, config.callbackFailRate());
        long delayMs = config.callbackDelayMs();
        try {
            if (delayMs <= 0) {
                submitToExecutor(state, messageId, vendorMsgId, dispatchTask);
                return;
            }
            callbackScheduler.schedule(
                    () -> submitToExecutor(state, messageId, vendorMsgId, dispatchTask),
                    delayMs,
                    TimeUnit.MILLISECONDS
            );
        } catch (RejectedExecutionException ex) {
            state.incrementCallbackErrorCount();
            log.warn("调度异步回调任务失败: vendor={}, messageId={}, vendorMsgId={}, error={}",
                    state.getVendorType().getCode(), messageId, vendorMsgId, ex.getMessage());
        }
    }

    void sendCallback(VendorRuntimeState state,
                      String messageId,
                      String vendorMsgId,
                      double callbackFailRate) {
        boolean delivered = !ProbabilityHelper.shouldTrigger(callbackFailRate, randomSupplier);
        String failReason = delivered ? null : DEFAULT_CALLBACK_FAIL_REASON;

        // 先落盘投递终态再推送回调：即使中台宕机错过推送，仍可通过主动查单对账收敛
        persistDeliveryOutcome(state, messageId, delivered, failReason);

        MockCallbackReq payload = MockCallbackReq.builder()
                .vendorCode(state.getVendorType().getCode())
                .messageId(messageId)
                .vendorMsgId(vendorMsgId)
                .delivered(delivered)
                .failReason(failReason)
                .build();

        try {
            callbackRestClient.post()
                    .uri(properties.getCallbackUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
            if (delivered) {
                state.incrementCallbackDeliveredCount();
            } else {
                state.incrementCallbackUndeliveredCount();
            }
        } catch (RestClientException ex) {
            state.incrementCallbackErrorCount();
            log.warn("异步回调notify-core失败: vendor={}, url={}, messageId={}, vendorMsgId={}, error={}",
                    state.getVendorType().getCode(), properties.getCallbackUrl(), messageId, vendorMsgId, ex.getMessage());
        } catch (RuntimeException ex) {
            state.incrementCallbackErrorCount();
            log.warn("异步回调处理发生未预期异常: vendor={}, messageId={}, vendorMsgId={}, error={}",
                    state.getVendorType().getCode(), messageId, vendorMsgId, ex.getMessage());
        }
    }

    /**
     * 获取当前配置的 notify-core 短信回调目标 URL。
     */
    public String getCallbackUrl() {
        return properties.getCallbackUrl();
    }

    /**
     * 同步或并发向 notify-core 重放一组指定回执，用于验证重复回调与乱序干扰下的状态机稳定性。
     *
     * <p>手动重放不修改供应商侧幂等表与正常接单统计，避免污染真实通道的投递终态与计数。</p>
     */
    public List<MockCallbackReplayAttemptResp> replayCallbacks(List<MockCallbackReq> payloads,
                                                               boolean concurrent,
                                                               long intervalMs) {
        if (concurrent) {
            return replayConcurrently(payloads);
        }
        return replaySequentially(payloads, intervalMs);
    }

    /**
     * 向 notify-core 同步推送单条重放回执并采集 HTTP 响应或失败详情。
     */
    public MockCallbackReplayAttemptResp sendReplayCallback(int sequence, MockCallbackReq payload) {
        int resolvedStatus = resolveAttemptStatus(payload);
        boolean delivered = Boolean.TRUE.equals(payload.getDelivered());
        try {
            ResponseEntity<String> response = callbackRestClient.post()
                    .uri(properties.getCallbackUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toEntity(String.class);
            int httpStatus = response.getStatusCode().value();
            boolean ok = response.getStatusCode().is2xxSuccessful();
            return new MockCallbackReplayAttemptResp(
                    sequence,
                    resolvedStatus,
                    delivered,
                    payload.getFailReason(),
                    ok,
                    httpStatus,
                    response.getBody(),
                    ok ? null : "回调返回非 2xx 状态码: " + httpStatus
            );
        } catch (RestClientResponseException ex) {
            log.warn("手动重放回调收到异常HTTP响应: sequence={}, status={}, httpStatus={}, messageId={}, vendorMsgId={}, error={}",
                    sequence, resolvedStatus, ex.getStatusCode().value(),
                    payload.getMessageId(), payload.getVendorMsgId(), ex.getMessage());
            String responseBody = ex.getResponseBodyAsString();
            return new MockCallbackReplayAttemptResp(
                    sequence,
                    resolvedStatus,
                    delivered,
                    payload.getFailReason(),
                    false,
                    ex.getStatusCode().value(),
                    responseBody.isEmpty() ? null : responseBody,
                    ex.getMessage()
            );
        } catch (RestClientException ex) {
            log.warn("手动重放回调调用notify-core失败: sequence={}, status={}, url={}, messageId={}, vendorMsgId={}, error={}",
                    sequence, resolvedStatus, properties.getCallbackUrl(),
                    payload.getMessageId(), payload.getVendorMsgId(), ex.getMessage());
            return failedReplayAttempt(sequence, payload, ex.getMessage());
        } catch (RuntimeException ex) {
            log.warn("手动重放回调发生未预期异常: sequence={}, status={}, messageId={}, vendorMsgId={}, error={}",
                    sequence, resolvedStatus, payload.getMessageId(), payload.getVendorMsgId(), ex.getMessage());
            return failedReplayAttempt(sequence, payload, ex.getMessage());
        }
    }

    private List<MockCallbackReplayAttemptResp> replaySequentially(List<MockCallbackReq> payloads, long intervalMs) {
        List<MockCallbackReplayAttemptResp> results = new ArrayList<>(payloads.size());
        for (int i = 0; i < payloads.size(); i++) {
            if (i > 0 && intervalMs > 0) {
                try {
                    Thread.sleep(intervalMs);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    for (int remaining = i; remaining < payloads.size(); remaining++) {
                        results.add(failedReplayAttempt(remaining + 1, payloads.get(remaining), "顺序重放等待间隔被中断"));
                    }
                    break;
                }
            }
            results.add(sendReplayCallback(i + 1, payloads.get(i)));
        }
        return results;
    }

    private List<MockCallbackReplayAttemptResp> replayConcurrently(List<MockCallbackReq> payloads) {
        CountDownLatch startGate = new CountDownLatch(1);
        List<CompletableFuture<MockCallbackReplayAttemptResp>> futures = new ArrayList<>(payloads.size());
        try {
            for (int i = 0; i < payloads.size(); i++) {
                int sequence = i + 1;
                MockCallbackReq payload = payloads.get(i);
                try {
                    futures.add(CompletableFuture.supplyAsync(() -> {
                        try {
                            startGate.await();
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            return failedReplayAttempt(sequence, payload, "并发重放等待起跑信号被中断");
                        }
                        return sendReplayCallback(sequence, payload);
                    }, callbackExecutor));
                } catch (RejectedExecutionException ex) {
                    log.warn("提交并发重放回调任务被拒绝: sequence={}, messageId={}, vendorMsgId={}, error={}",
                            sequence, payload.getMessageId(), payload.getVendorMsgId(), ex.getMessage());
                    futures.add(CompletableFuture.completedFuture(
                            failedReplayAttempt(sequence, payload, "并发重放线程池拒绝执行: " + ex.getMessage())));
                }
            }
        } finally {
            // 始终放行起跑门闩，避免部分提交异常时已入队工作线程永久挂起
            startGate.countDown();
        }

        List<MockCallbackReplayAttemptResp> results = new ArrayList<>(futures.size());
        for (int i = 0; i < futures.size(); i++) {
            int sequence = i + 1;
            MockCallbackReq payload = payloads.get(i);
            try {
                results.add(futures.get(i).join());
            } catch (CompletionException ex) {
                Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                results.add(failedReplayAttempt(sequence, payload, cause.getMessage()));
            }
        }
        return results;
    }

    private MockCallbackReplayAttemptResp failedReplayAttempt(int sequence,
                                                              MockCallbackReq payload,
                                                              String errorMessage) {
        return new MockCallbackReplayAttemptResp(
                sequence,
                resolveAttemptStatus(payload),
                Boolean.TRUE.equals(payload.getDelivered()),
                payload.getFailReason(),
                false,
                null,
                null,
                errorMessage
        );
    }

    private int resolveAttemptStatus(MockCallbackReq payload) {
        if (payload.getStatus() != null) {
            return payload.getStatus();
        }
        return Boolean.TRUE.equals(payload.getDelivered()) ? 30 : 40;
    }

    private void persistDeliveryOutcome(VendorRuntimeState state,
                                        String messageId,
                                        boolean delivered,
                                        String failReason) {
        if (idempotencyStore == null || messageId == null) {
            return;
        }
        try {
            idempotencyStore.recordDeliveryResult(state.getVendorType(), messageId, delivered, failReason);
        } catch (RuntimeException ex) {
            log.warn("持久化模拟供应商投递结果失败: vendor={}, messageId={}, delivered={}, error={}",
                    state.getVendorType().getCode(), messageId, delivered, ex.getMessage());
        }
    }

    private void submitToExecutor(VendorRuntimeState state,
                                  String messageId,
                                  String vendorMsgId,
                                  Runnable task) {
        try {
            callbackExecutor.execute(task);
        } catch (RejectedExecutionException ex) {
            state.incrementCallbackErrorCount();
            log.warn("提交异步回调任务到工作线程池被拒绝: vendor={}, messageId={}, vendorMsgId={}, error={}",
                    state.getVendorType().getCode(), messageId, vendorMsgId, ex.getMessage());
        }
    }
}
