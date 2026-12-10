package com.notifyhub.core.controller;

import com.notifyhub.core.common.Result;
import com.notifyhub.core.model.dto.CircuitBreakerStatusResp;
import com.notifyhub.core.service.CircuitBreakerMonitorService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 熔断器实时监控接口。
 */
@RestController
@RequestMapping("/api/v1/monitor")
@RequiredArgsConstructor
public class CircuitBreakerMonitorController {

    private final CircuitBreakerMonitorService circuitBreakerMonitorService;

    /**
     * 查询所有已注册 Resilience4j 熔断器的实时状态、失败率、慢调用比例及请求统计。
     */
    @GetMapping("/circuit-breakers")
    public Result<List<CircuitBreakerStatusResp>> getCircuitBreakers() {
        return Result.success(circuitBreakerMonitorService.listCircuitBreakerStatuses());
    }
}
