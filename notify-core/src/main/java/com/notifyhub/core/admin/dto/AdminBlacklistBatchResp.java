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
public class AdminBlacklistBatchResp {

    private String channelType;
    private int requestedCount;
    private int addedCount;
    private int existedCount;
    private int invalidCount;
    private List<String> invalidReceivers;
}
