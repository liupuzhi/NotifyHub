package com.notifyhub.core.model.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 外部短信异步回执回调请求参数。
 */
@Data
public class SmsCallbackReq {

    /** 供应商编码（可选，回调早于外发回写到达时用于补填） */
    @Size(max = 32, message = "vendorCode长度不能超过32")
    private String vendorCode;

    /** 中台全局唯一消息 ID */
    @Size(max = 64, message = "messageId长度不能超过64")
    private String messageId;

    /** 供应商返回的外部流水号 */
    @Size(max = 64, message = "vendorMsgId长度不能超过64")
    private String vendorMsgId;

    /** 是否送达成功：true-已送达(30)，false-终态失败(40) */
    @NotNull(message = "delivered不能为空")
    private Boolean delivered;

    /** 失败原因（delivered=false 时生效） */
    private String failReason;

    /**
     * 可选目标状态码（供重放/乱序干扰测试显式指定 20-通道已受理、30-已送达、40-终态失败；
     * 常规外部回执不传该字段，由 {@link #delivered} 映射为 30 或 40）。
     */
    private Integer status;
}
