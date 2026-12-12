package com.notifyhub.mock.model.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 回调 notify-core 的短信回执请求体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MockCallbackReq {

    /** 供应商编码: VENDOR_A / VENDOR_B */
    private String vendorCode;

    /** 中台全局唯一消息 ID */
    private String messageId;

    /** 外部供应商生成的流水号 */
    private String vendorMsgId;

    /** 是否送达成功 */
    private Boolean delivered;

    /** 失败原因（delivered=false 时填充） */
    private String failReason;

    /**
     * 可选目标状态码（仅重放/乱序干扰场景填充：20-通道已受理、30-已送达、40-终态失败）。
     * 常规异步回执保持为 null 且不序列化该字段，兼容既有契约。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer status;
}
