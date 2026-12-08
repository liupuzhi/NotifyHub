package com.notifyhub.mock.model.dto;

/**
 * 单个模拟供应商累计接单与回执统计计数快照。
 */
public record VendorStatsSnapshot(
        long totalRequests,
        long acceptedCount,
        long failedCount,
        long duplicateSuppressedCount,
        long callbackDeliveredCount,
        long callbackUndeliveredCount,
        long callbackErrorCount
) {
}
