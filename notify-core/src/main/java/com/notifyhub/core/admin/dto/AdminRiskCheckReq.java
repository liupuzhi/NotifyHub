package com.notifyhub.core.admin.dto;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminRiskCheckReq {

    @NotNull(message = "文案内容不能为 null")
    private String content;

    /** 可选：SMS / EMAIL，默认 SMS */
    private String channelType;
}
