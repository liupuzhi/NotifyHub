package com.notifyhub.core.client;

import com.notifyhub.core.channel.ChannelSendResult;
import com.notifyhub.core.mq.MessageDispatchExecutor;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 短信供应商容灾网关：通过 Resilience4j 保护主通道 {@code VENDOR_A}，
 * 在主通道熔断（{@code OPEN} / {@code HALF_OPEN} 限流）或明确未送达失败时无感降级切流至 {@code VENDOR_B}。
 *
 * <p>防双发边界：若主通道发生响应读超时或网关超时（{@code 5003 VENDOR_TIMEOUT}），
 * 熔断器仍会将其计为失败以加速跳闸保护后续流量，但当前这条「可能已送达主通道」的消息
 * 禁止盲切 {@code VENDOR_B}，而是原样上抛落 {@code 45 结果未知} 并交由回执或对账收敛。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SmsVendorGateway {

    public static final String VENDOR_A_CIRCUIT_BREAKER = "vendorA";

    private final VendorClient vendorClient;

    /**
     * 发送短信：优先走主通道 {@code VENDOR_A}，触发熔断或确定未送达失败时自动切流至 {@code VENDOR_B}。
     */
    @CircuitBreaker(name = VENDOR_A_CIRCUIT_BREAKER, fallbackMethod = "fallbackToVendorB")
    public ChannelSendResult send(String messageId, String receiver, String content) {
        String vendorMsgId = vendorClient.sendViaVendorA(messageId, receiver, content);
        return ChannelSendResult.of(VendorClient.VENDOR_A_CODE, vendorMsgId);
    }

    /**
     * Resilience4j 熔断与异常降级回调（在 {@code vendorA} 滑动窗口记录完本次调用结果后执行）。
     */
    ChannelSendResult fallbackToVendorB(String messageId, String receiver, String content, Throwable cause) {
        if (cause instanceof Error error) {
            throw error;
        }
        if (cause instanceof CallNotPermittedException) {
            log.warn("主通道 VENDOR_A 熔断器拒绝放行，快速切流至备用通道 VENDOR_B: messageId={}, reason={}",
                    messageId, cause.getMessage());
            return sendViaBackup(messageId, receiver, content);
        }
        if (!MessageDispatchExecutor.isRetryable(cause)) {
            log.warn("主通道 VENDOR_A 响应超时结果未知，禁止盲切 VENDOR_B 防重复发送: messageId={}, error={}",
                    messageId, cause.getMessage());
            throw asRuntimeException(cause);
        }
        log.warn("主通道 VENDOR_A 调用失败且确定未送达，降级切流至备用通道 VENDOR_B: messageId={}, error={}",
                messageId, cause.getMessage());
        return sendViaBackup(messageId, receiver, content);
    }

    private ChannelSendResult sendViaBackup(String messageId, String receiver, String content) {
        String vendorMsgId = vendorClient.sendViaVendorB(messageId, receiver, content);
        return ChannelSendResult.of(VendorClient.VENDOR_B_CODE, vendorMsgId);
    }

    private RuntimeException asRuntimeException(Throwable cause) {
        if (cause instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return new IllegalStateException("主通道调用异常: " + cause.getMessage(), cause);
    }
}
