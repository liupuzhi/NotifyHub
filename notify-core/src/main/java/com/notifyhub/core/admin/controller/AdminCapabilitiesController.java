package com.notifyhub.core.admin.controller;

import com.notifyhub.core.admin.dto.AdminCapabilitiesResp;
import com.notifyhub.core.common.Result;
import com.notifyhub.core.config.AdminProperties;
import com.notifyhub.core.config.ChaosLabProperties;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.risk.SmsBillingCalculator;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理台运行时能力与风控参数发现接口（免鉴权白名单）。
 */
@RestController
@RequestMapping("/api/v1/admin/capabilities")
@RequiredArgsConstructor
public class AdminCapabilitiesController {

    private final AdminProperties adminProperties;
    private final ChaosLabProperties chaosLabProperties;
    private final SmsBillingCalculator smsBillingCalculator;
    private final StatusReaperProperties statusReaperProperties;

    @Value("${notify.blacklist.skip-high-priority:true}")
    private boolean blacklistSkipHighPriority;

    @GetMapping
    public Result<AdminCapabilitiesResp> capabilities() {
        return Result.success(AdminCapabilitiesResp.builder()
                .authEnabled(adminProperties.isAuthEnabled())
                .chaosLabEnabled(chaosLabProperties.isEnabled())
                .maxSmsSegments(smsBillingCalculator.getMaxSegments())
                .blacklistSkipHighPriority(blacklistSkipHighPriority)
                .highPriorityDefaultTtlSeconds(statusReaperProperties.getHighPriorityDefaultTtlSeconds())
                .lowPriorityDefaultTtlSeconds(statusReaperProperties.getLowPriorityDefaultTtlSeconds())
                .emailDefaultTtlSeconds(statusReaperProperties.getEmailDefaultTtlSeconds())
                .build());
    }
}
