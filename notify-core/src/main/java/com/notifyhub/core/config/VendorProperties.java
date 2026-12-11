package com.notifyhub.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * 外部短信供应商通道与独立连接池配置。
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

    /** 全局默认 HTTP 建连超时时间（毫秒） */
    private int connectTimeoutMs = 2000;

    /** 全局默认 HTTP 读取超时时间（毫秒） */
    private int readTimeoutMs = 5000;

    /** 主供应商 VENDOR_A 独立连接池与超时配置 */
    private HttpPoolProperties vendorA = new HttpPoolProperties();

    /** 备用供应商 VENDOR_B 独立连接池与超时配置 */
    private HttpPoolProperties vendorB = new HttpPoolProperties();

    /**
     * 按供应商编码解析主动查单地址模板；未显式配置时按发送接口路径约定自动推导。
     */
    public String resolveQueryUrl(String vendorCode) {
        if ("VENDOR_B".equalsIgnoreCase(vendorCode)) {
            return StringUtils.hasText(vendorBQueryUrl) ? vendorBQueryUrl : deriveQueryUrl(vendorBUrl);
        }
        return StringUtils.hasText(vendorAQueryUrl) ? vendorAQueryUrl : deriveQueryUrl(vendorAUrl);
    }

    /**
     * 解析指定连接池的有效建连超时（毫秒），未单独配置时回退到全局 {@link #connectTimeoutMs}。
     */
    public int resolveConnectTimeoutMs(HttpPoolProperties pool) {
        Integer override = pool != null ? pool.getConnectTimeoutMs() : null;
        return Math.max(1, override != null ? override : connectTimeoutMs);
    }

    /**
     * 解析指定连接池的有效读取超时（毫秒），未单独配置时回退到全局 {@link #readTimeoutMs}。
     */
    public int resolveReadTimeoutMs(HttpPoolProperties pool) {
        Integer override = pool != null ? pool.getReadTimeoutMs() : null;
        return Math.max(1, override != null ? override : readTimeoutMs);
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

    /**
     * 单个外部供应商通道的 HttpClient 5 连接池配置。
     */
    @Data
    public static class HttpPoolProperties {

        /** 连接池最大总连接数 */
        private int maxTotal = 64;

        /** 单路由最大并发连接数（供应商指向单一主机端口时避免默认 5 成为瓶颈） */
        private int maxPerRoute = 64;

        /** 从连接池借用连接的最大等待时间（毫秒），防止慢通道耗尽池后无限阻塞 */
        private int connectionRequestTimeoutMs = 1000;

        /** 建连超时（毫秒），为空时继承顶层 {@code notify.vendor.connect-timeout-ms} */
        private Integer connectTimeoutMs;

        /** 读取超时（毫秒），为空时继承顶层 {@code notify.vendor.read-timeout-ms} */
        private Integer readTimeoutMs;

        /** 空闲连接回收阈值（秒） */
        private int idleEvictSeconds = 30;

        /** 复用空闲连接前的存活校验间隔（秒） */
        private int validateAfterInactivitySeconds = 5;
    }
}
