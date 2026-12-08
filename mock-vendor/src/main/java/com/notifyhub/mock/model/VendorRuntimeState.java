package com.notifyhub.mock.model;

import com.notifyhub.mock.model.dto.VendorStatsSnapshot;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * 单个模拟供应商的线程安全运行时配置与统计状态。
 */
public class VendorRuntimeState {

    private final MockVendorType vendorType;
    private final AtomicReference<VendorConfigSnapshot> configRef;
    private final AtomicLong totalRequests = new AtomicLong();
    private final AtomicLong acceptedCount = new AtomicLong();
    private final AtomicLong failedCount = new AtomicLong();
    private final AtomicLong duplicateSuppressedCount = new AtomicLong();
    private final AtomicLong callbackDeliveredCount = new AtomicLong();
    private final AtomicLong callbackUndeliveredCount = new AtomicLong();
    private final AtomicLong callbackErrorCount = new AtomicLong();

    /**
     * 使用初始配置创建供应商运行时状态。
     */
    public VendorRuntimeState(MockVendorType vendorType, VendorConfigSnapshot initialConfig) {
        this.vendorType = vendorType;
        this.configRef = new AtomicReference<>(initialConfig);
    }

    public MockVendorType getVendorType() {
        return vendorType;
    }

    public VendorConfigSnapshot getConfig() {
        return configRef.get();
    }

    public void updateConfig(VendorConfigSnapshot newConfig) {
        configRef.set(newConfig);
    }

    /**
     * 原子合并更新配置快照，避免并发部分更新互相覆盖。
     */
    public VendorConfigSnapshot updateConfig(UnaryOperator<VendorConfigSnapshot> updater) {
        return configRef.updateAndGet(updater);
    }

    /**
     * 采集当前累计接单与回执统计计数快照。
     */
    public VendorStatsSnapshot snapshotStats() {
        return new VendorStatsSnapshot(
                totalRequests.get(),
                acceptedCount.get(),
                failedCount.get(),
                duplicateSuppressedCount.get(),
                callbackDeliveredCount.get(),
                callbackUndeliveredCount.get(),
                callbackErrorCount.get()
        );
    }

    public long incrementTotalRequests() {
        return totalRequests.incrementAndGet();
    }

    public long incrementAcceptedCount() {
        return acceptedCount.incrementAndGet();
    }

    public long incrementFailedCount() {
        return failedCount.incrementAndGet();
    }

    public long incrementDuplicateSuppressedCount() {
        return duplicateSuppressedCount.incrementAndGet();
    }

    public long incrementCallbackDeliveredCount() {
        return callbackDeliveredCount.incrementAndGet();
    }

    public long incrementCallbackUndeliveredCount() {
        return callbackUndeliveredCount.incrementAndGet();
    }

    public long incrementCallbackErrorCount() {
        return callbackErrorCount.incrementAndGet();
    }

    public long getTotalRequests() {
        return totalRequests.get();
    }

    public long getAcceptedCount() {
        return acceptedCount.get();
    }

    public long getFailedCount() {
        return failedCount.get();
    }

    public long getDuplicateSuppressedCount() {
        return duplicateSuppressedCount.get();
    }

    public long getCallbackDeliveredCount() {
        return callbackDeliveredCount.get();
    }

    public long getCallbackUndeliveredCount() {
        return callbackUndeliveredCount.get();
    }

    public long getCallbackErrorCount() {
        return callbackErrorCount.get();
    }
}
