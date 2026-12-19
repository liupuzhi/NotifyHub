package com.notifyhub.core.admin.controller;

import com.notifyhub.core.admin.service.ChaosProxyService;
import com.notifyhub.core.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 容灾与混沌演练台统一代理控制器（受 notify.chaos-lab.enabled 开关控制）。
 */
@RestController
@RequestMapping("/api/v1/admin/chaos")
@RequiredArgsConstructor
public class AdminChaosController {

    private final ChaosProxyService chaosProxyService;

    @GetMapping("/vendors")
    public Result<Map<String, Object>> getVendorStatus() {
        return Result.success(chaosProxyService.getVendorStatus());
    }

    @PostMapping("/vendors/config")
    public Result<Map<String, Object>> updateVendorConfig(@RequestBody(required = false) Map<String, Object> body) {
        return Result.success(chaosProxyService.updateVendorConfig(body));
    }

    @PostMapping("/callback/replay")
    public Result<Map<String, Object>> replayCallbacks(@RequestBody(required = false) Map<String, Object> body) {
        return Result.success(chaosProxyService.replayCallbacks(body));
    }

    @PostMapping("/idempotency/reset")
    public Result<Map<String, Object>> resetIdempotency() {
        return Result.success(chaosProxyService.resetIdempotency());
    }
}
