package com.notifyhub.mock.service;

import com.notifyhub.mock.common.ProbabilityHelper;
import com.notifyhub.mock.config.MockVendorProperties;
import com.notifyhub.mock.model.VendorConfigSnapshot;
import com.notifyhub.mock.model.VendorRuntimeState;
import com.notifyhub.mock.model.dto.MockCallbackReq;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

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
