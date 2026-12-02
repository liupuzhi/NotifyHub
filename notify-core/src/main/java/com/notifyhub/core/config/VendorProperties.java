package com.notifyhub.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 外部短信供应商通道配置。
 */
@Data
@ConfigurationProperties(prefix = "notify.vendor")
public class VendorProperties {

    /** 主供应商 VENDOR_A 发送接口地址 */
    private String vendorAUrl;

    /** 备用供应商 VENDOR_B 发送接口地址 */
    private String vendorBUrl;

    /** HTTP 连接超时时间（毫秒） */
    private int connectTimeoutMs = 2000;

    /** HTTP 读取超时时间（毫秒） */
    private int readTimeoutMs = 5000;
}
