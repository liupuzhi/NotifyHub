package com.notifyhub.core.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 渠道黑名单分页列表响应。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminBlacklistListResp {

    private String channelType;
    private boolean skipHighPriority;
    private long totalInChannel;
    private List<String> records;
    private long total;
    private long page;
    private long size;
    private long pages;
}
