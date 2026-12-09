package com.notifyhub.mock.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 模拟供应商主动查单响应体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MockQueryResp {

    /** 供应商编码: VENDOR_A / VENDOR_B */
    private String vendorCode;

    /** 中台全局唯一消息 ID */
    private String messageId;

    /** 供应商外部流水号（未查到或仍在受理中时为空） */
    private String vendorMsgId;

    /** 投递结果: NOT_FOUND / PENDING / DELIVERED / FAILED */
    private String deliveryStatus;

    /** 投递失败原因（deliveryStatus=FAILED 时有值） */
    private String failReason;
}
