package com.notifyhub.core.admin.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminBlacklistBatchReq {

    private String channelType;

    @NotEmpty(message = "接收人列表不能为空")
    private List<String> receivers;
}
