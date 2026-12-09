package com.notifyhub.core.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 外部短信供应商主动查单响应 DTO。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VendorDeliveryQueryResp {

    public static final String STATUS_NOT_FOUND = "NOT_FOUND";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_DELIVERED = "DELIVERED";
    public static final String STATUS_FAILED = "FAILED";

    /** 供应商编码: VENDOR_A / VENDOR_B */
    private String vendorCode;

    /** 中台全局唯一消息 ID */
    private String messageId;

    /** 供应商外部流水号（未查到或受理中时可能为空） */
    private String vendorMsgId;

    /** 投递结果: NOT_FOUND / PENDING / DELIVERED / FAILED */
    private String deliveryStatus;

    /** 投递失败原因（deliveryStatus=FAILED 时有值） */
    private String failReason;
}
