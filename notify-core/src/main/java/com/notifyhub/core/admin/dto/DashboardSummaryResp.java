package com.notifyhub.core.admin.dto;

import com.notifyhub.core.model.entity.MsgRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 监控概览聚合响应（支持 1h / 24h / 7d 时间窗）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DashboardSummaryResp {

    private String range;
    private LocalDateTime windowStart;
    private LocalDateTime generatedAt;

    private long totalCount;
    private long smsCount;
    private long emailCount;
    private long deliveredCount;
    private long failedCount;
    private long cancelledFailedCount;
    private long unknownCount;
    private long inFlightCount;
    private long acceptedCount;
    private long sendingCount;
    private long vendorAcceptedCount;

    /** 终态送达率百分比 30 / (30 + 40)，无终态样本时为 null */
    private Double deliveryRate;

    private long vendorACount;
    private long vendorBCount;
    private long emailMockCount;

    private List<DashboardTrendPoint> trend;
    private List<MsgRecord> recentAnomalies;
    private List<AdminBatchTaskResp> activeBatchTasks;
}
