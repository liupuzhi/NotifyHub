package com.notifyhub.core.client;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import lombok.Getter;

/**
 * 外部供应商调用异常：在 {@link BizException} 基础上携带实际调用的供应商编码，
 * 便于超时落 {@code 45 结果未知} 时精确记录对账目标通道（{@code VENDOR_A} / {@code VENDOR_B}）。
 */
@Getter
public class VendorCallException extends BizException {

    private final String vendorCode;

    public VendorCallException(ErrorCode errorCode, String vendorCode, String message) {
        super(errorCode, message);
        this.vendorCode = vendorCode;
    }
}
