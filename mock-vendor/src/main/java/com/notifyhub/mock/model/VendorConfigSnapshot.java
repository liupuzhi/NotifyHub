package com.notifyhub.mock.model;

/**
 * 单个模拟供应商的不可变配置快照。
 */
public record VendorConfigSnapshot(
        long delayMs,
        double failRate,
        long callbackDelayMs,
        double callbackFailRate
) {

    public VendorConfigSnapshot {
        if (delayMs < 0) {
            throw new IllegalArgumentException("delayMs不能小于0");
        }
        if (Double.isNaN(failRate) || failRate < 0.0 || failRate > 1.0) {
            throw new IllegalArgumentException("failRate必须在0.0到1.0之间");
        }
        if (callbackDelayMs < 0) {
            throw new IllegalArgumentException("callbackDelayMs不能小于0");
        }
        if (Double.isNaN(callbackFailRate) || callbackFailRate < 0.0 || callbackFailRate > 1.0) {
            throw new IllegalArgumentException("callbackFailRate必须在0.0到1.0之间");
        }
    }
}
