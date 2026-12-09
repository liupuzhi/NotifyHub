package com.notifyhub.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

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

    /** 主供应商 VENDOR_A 送达状态主动查单地址模板（含 {messageId} 占位符） */
    private String vendorAQueryUrl;

    /** 备用供应商 VENDOR_B 送达状态主动查单地址模板（含 {messageId} 占位符） */
    private String vendorBQueryUrl;

    /** HTTP 连接超时时间（毫秒） */
    private int connectTimeoutMs = 2000;

    /** HTTP 读取超时时间（毫秒） */
    private int readTimeoutMs = 5000;

    /**
     * 按供应商编码解析主动查单地址模板；未显式配置时按发送接口路径约定自动推导。
     */
    public String resolveQueryUrl(String vendorCode) {
        if ("VENDOR_B".equalsIgnoreCase(vendorCode)) {
            return StringUtils.hasText(vendorBQueryUrl) ? vendorBQueryUrl : deriveQueryUrl(vendorBUrl);
        }
        return StringUtils.hasText(vendorAQueryUrl) ? vendorAQueryUrl : deriveQueryUrl(vendorAUrl);
    }

    private String deriveQueryUrl(String sendUrl) {
        if (!StringUtils.hasText(sendUrl)) {
            return null;
        }
        if (sendUrl.endsWith("/send")) {
            return sendUrl.substring(0, sendUrl.length() - "/send".length()) + "/messages/{messageId}";
        }
        return sendUrl + "/messages/{messageId}";
    }
}
