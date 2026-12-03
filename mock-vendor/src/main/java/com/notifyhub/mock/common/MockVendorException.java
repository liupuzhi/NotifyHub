package com.notifyhub.mock.common;

import com.notifyhub.mock.model.MockVendorType;
import lombok.Getter;

/**
 * 模拟外部供应商主动注入的发送异常（映射为 HTTP 500）。
 */
@Getter
public class MockVendorException extends RuntimeException {

    private final MockVendorType vendorType;

    public MockVendorException(MockVendorType vendorType, String message) {
        super(message);
        this.vendorType = vendorType;
    }
}
