package com.notifyhub.core.model.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.Map;

/**
 * 统一消息发送请求参数。
 */
@Data
public class MessageSendReq {

    /** 上游业务防重 ID */
    @NotBlank(message = "bizId不能为空")
    @Size(max = 64, message = "bizId长度不能超过64")
    private String bizId;

    /** 消息模板编码 */
    @NotBlank(message = "templateCode不能为空")
    @Size(max = 64, message = "templateCode长度不能超过64")
    private String templateCode;

    /** 接收人（手机号/邮箱） */
    @NotBlank(message = "receiver不能为空")
    @Size(max = 64, message = "receiver长度不能超过64")
    private String receiver;

    /** 模板占位符参数（可选） */
    private Map<String, Object> params;

    /** 单次请求自定义有效发送时长（秒，可选）；优先于模板与系统默认 TTL */
    @Min(value = 1, message = "ttlSeconds必须大于0")
    private Integer ttlSeconds;
}
