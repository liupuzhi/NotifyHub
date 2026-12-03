package com.notifyhub.mock.model;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Locale;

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

    /**
     * 按供应商编码解析枚举（忽略前后空白与大小写）。
     */
    public static MockVendorType fromCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("vendorCode不能为空");
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        for (MockVendorType type : values()) {
            if (type.code.equals(normalized)) {
                return type;
            }
        }
        throw new IllegalArgumentException("不支持的vendorCode: " + code + "，仅支持 VENDOR_A 或 VENDOR_B");
    }
}
