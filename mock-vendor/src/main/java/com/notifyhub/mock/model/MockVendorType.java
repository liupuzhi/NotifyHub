package com.notifyhub.mock.model;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 模拟外部短信供应商枚举。
 */
@Getter
@AllArgsConstructor
public enum MockVendorType {

    VENDOR_A("VENDOR_A", "VA_"),
    VENDOR_B("VENDOR_B", "VB_");

    private final String code;
    private final String msgIdPrefix;
}
