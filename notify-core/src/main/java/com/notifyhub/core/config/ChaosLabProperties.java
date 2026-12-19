package com.notifyhub.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 容灾与混沌演练台（Chaos Lab）代理开关与上游连接配置。
 */
@Data
@Component
@ConfigurationProperties(prefix = "notify.chaos-lab")
public class ChaosLabProperties {

    /** 演练台代理总开关；生产环境置 false 时 /api/v1/admin/chaos/** 统一返回 403 */
    private boolean enabled = true;

    /** mock-vendor 根地址（为空时自动从 notify.vendor.vendor-a-url 提取协议与主机端口） */
    private String mockVendorBaseUrl;

    /** 演练代理连接超时（毫秒） */
    private int connectTimeoutMs = 1500;

    /** 演练代理读取超时（毫秒） */
    private int readTimeoutMs = 5000;
}
