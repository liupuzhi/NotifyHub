package com.notifyhub.core.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 监控概览分时趋势桶。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DashboardTrendPoint {

    private String bucket;
    private long total;
    private long delivered;
    private long failed;
    private long unknown;
    private long inFlight;
}
