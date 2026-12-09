package com.notifyhub.core.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 拉黑接收人请求参数。
 */
@Data
public class BlacklistAddReq {

    /** 接收人（手机号或邮箱） */
    @NotBlank(message = "receiver不能为空")
    @Size(max = 64, message = "receiver长度不能超过64")
    private String receiver;

    /** 渠道类型: SMS / EMAIL（可选，默认 SMS） */
    private String channelType;
}
