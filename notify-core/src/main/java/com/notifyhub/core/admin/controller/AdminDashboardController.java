package com.notifyhub.core.admin.controller;

import com.notifyhub.core.admin.dto.DashboardSummaryResp;
import com.notifyhub.core.admin.service.AdminDashboardService;
import com.notifyhub.core.common.Result;
import com.notifyhub.core.model.dto.CircuitBreakerStatusResp;
import com.notifyhub.core.service.CircuitBreakerMonitorService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端监控概览与熔断器遥测接口。
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminDashboardController {

    private final AdminDashboardService adminDashboardService;
    private final CircuitBreakerMonitorService circuitBreakerMonitorService;

    @GetMapping("/dashboard/summary")
    public Result<DashboardSummaryResp> summary(
            @RequestParam(value = "range", defaultValue = "24h") String range) {
        return Result.success(adminDashboardService.getSummary(range));
    }

    @GetMapping("/monitor/circuit-breakers")
    public Result<List<CircuitBreakerStatusResp>> circuitBreakers() {
        return Result.success(circuitBreakerMonitorService.listCircuitBreakerStatuses());
    }
}
