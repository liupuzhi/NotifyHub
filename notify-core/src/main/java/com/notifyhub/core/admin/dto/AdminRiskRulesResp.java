package com.notifyhub.core.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminRiskRulesResp {

    private List<String> sensitiveWords;
    private int singleSegmentMaxLength;
    private int multiSegmentUnitLength;
    private int maxSmsSegments;
    private int maxSmsLength;
    private boolean blacklistSkipHighPriority;
}
