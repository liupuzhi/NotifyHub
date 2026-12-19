package com.notifyhub.core.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 管理台运行时能力与关键风控参数发现响应（白名单接口）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminCapabilitiesResp {

    private boolean authEnabled;
    private boolean chaosLabEnabled;
    private int maxSmsSegments;
    private boolean blacklistSkipHighPriority;
    private long highPriorityDefaultTtlSeconds;
    private long lowPriorityDefaultTtlSeconds;
    private long emailDefaultTtlSeconds;
}
