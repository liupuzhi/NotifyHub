package com.notifyhub.core.admin.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.admin.dto.AdminBatchTaskResp;
import com.notifyhub.core.admin.dto.DashboardSummaryResp;
import com.notifyhub.core.admin.dto.DashboardTrendPoint;
import com.notifyhub.core.admin.dto.MsgRecordSummaryRow;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 监控概览聚合服务：基于 idx_create_time 索引按 1h / 24h / 7d 窗口汇总核心遥测数据。
 */
@Service
@RequiredArgsConstructor
public class AdminDashboardService {

    private final MsgRecordMapper msgRecordMapper;
    private final AdminBatchTaskService adminBatchTaskService;

    public DashboardSummaryResp getSummary(String range) {
        String normalizedRange = normalizeRange(range);
        LocalDateTime dbNow = msgRecordMapper.selectDbNow();
        if (dbNow == null) {
            dbNow = LocalDateTime.now();
        }
        LocalDateTime windowStart = switch (normalizedRange) {
            case "1h" -> dbNow.minusHours(1);
            case "7d" -> dbNow.minusDays(7);
            default -> dbNow.minusHours(24);
        };

        MsgRecordSummaryRow row = msgRecordMapper.selectSummaryStats(windowStart);
        long total = row != null ? row.getTotalCount() : 0L;
        long sms = row != null ? row.getSmsCount() : 0L;
        long email = row != null ? row.getEmailCount() : 0L;
        long delivered = row != null ? row.getDeliveredCount() : 0L;
        long failed = row != null ? row.getFailedCount() : 0L;
        long cancelledFailed = row != null ? row.getCancelledFailedCount() : 0L;
        long unknown = row != null ? row.getUnknownCount() : 0L;
        long accepted = row != null ? row.getAcceptedCount() : 0L;
        long sending = row != null ? row.getSendingCount() : 0L;
        long vendorAccepted = row != null ? row.getVendorAcceptedCount() : 0L;
        long inFlight = accepted + sending + vendorAccepted + unknown;

        Double deliveryRate = null;
        long terminal = delivered + failed;
        if (terminal > 0) {
            deliveryRate = Math.round(delivered * 10000.0 / terminal) / 100.0;
        }

        List<DashboardTrendPoint> trend = msgRecordMapper.selectTrendBuckets(windowStart, normalizedRange);

        List<MsgRecord> recentAnomalies = msgRecordMapper.selectList(
                Wrappers.<MsgRecord>lambdaQuery()
                        .ge(MsgRecord::getCreateTime, windowStart)
                        .in(MsgRecord::getStatus, List.of(MsgStatus.UNKNOWN, MsgStatus.FAILED))
                        .orderByDesc(MsgRecord::getId)
                        .last("LIMIT 5"));

        List<AdminBatchTaskResp> activeBatchTasks = adminBatchTaskService.listActiveTasks(5);

        return DashboardSummaryResp.builder()
                .range(normalizedRange)
                .windowStart(windowStart)
                .generatedAt(dbNow)
                .totalCount(total)
                .smsCount(sms)
                .emailCount(email)
                .deliveredCount(delivered)
                .failedCount(failed)
                .cancelledFailedCount(cancelledFailed)
                .unknownCount(unknown)
                .inFlightCount(inFlight)
                .acceptedCount(accepted)
                .sendingCount(sending)
                .vendorAcceptedCount(vendorAccepted)
                .deliveryRate(deliveryRate)
                .vendorACount(row != null ? row.getVendorACount() : 0L)
                .vendorBCount(row != null ? row.getVendorBCount() : 0L)
                .emailMockCount(row != null ? row.getEmailMockCount() : 0L)
                .trend(trend)
                .recentAnomalies(recentAnomalies)
                .activeBatchTasks(activeBatchTasks)
                .build();
    }

    private String normalizeRange(String range) {
        if ("1h".equalsIgnoreCase(range)) {
            return "1h";
        }
        if ("7d".equalsIgnoreCase(range)) {
            return "7d";
        }
        return "24h";
    }
}
