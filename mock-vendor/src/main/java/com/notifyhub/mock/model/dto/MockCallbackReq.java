package com.notifyhub.mock.model.dto;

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
}
