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
public class AdminRiskCheckResp {

    private String channelType;
    private int charCount;
    private int smsSegments;
    private int maxSmsSegments;
    private boolean exceedsBillingLimit;
    private String firstSensitiveWord;
    private List<HitSpan> sensitiveHits;
    private boolean passed;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HitSpan {
        private String word;
        private int start;
        private int end;
    }
}
