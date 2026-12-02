package com.notifyhub.core.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 模拟外部供应商发送接口响应体。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class VendorSendResp {

    /** 外部供应商返回的流水号 */
    private String vendorMsgId;
}
