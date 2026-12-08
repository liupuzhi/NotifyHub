package com.notifyhub.mock.config;

import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.VendorConfigSnapshot;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 模拟供应商默认配置属性。
 */
@Data
@ConfigurationProperties(prefix = "mock")
public class MockVendorProperties {

    /** 中台短信异步回调地址 */
    private String callbackUrl = "http://localhost:8080/api/v1/callback/sms";

    /** 回调 HTTP 连接超时时间（毫秒） */
    private int callbackConnectTimeoutMs = 2000;

    /** 回调 HTTP 读取超时时间（毫秒） */
    private int callbackReadTimeoutMs = 5000;

    /** 异步回调线程池参数 */
    private CallbackExecutorProperties callbackExecutor = new CallbackExecutorProperties();

    /** 主供应商 VENDOR_A 默认故障注入配置 */
    private VendorSetting vendorA = new VendorSetting();

    /** 备用供应商 VENDOR_B 默认故障注入配置 */
    private VendorSetting vendorB = new VendorSetting();

    /** 供应商侧业务幂等配置 */
    private IdempotencyProperties idempotency = new IdempotencyProperties();

    /**
     * 按供应商枚举读取初始配置快照。
     */
    public VendorConfigSnapshot toInitialSnapshot(MockVendorType vendorType) {
        VendorSetting setting = switch (vendorType) {
            case VENDOR_A -> vendorA;
            case VENDOR_B -> vendorB;
        };
        return new VendorConfigSnapshot(
                setting.getDelayMs(),
                setting.getFailRate(),
                setting.getCallbackDelayMs(),
                setting.getCallbackFailRate()
        );
    }

    /**
     * 单个供应商默认延迟与故障参数。
     */
    @Data
    public static class VendorSetting {

        private long delayMs = 0L;
        private double failRate = 0.0;
        private long callbackDelayMs = 200L;
        private double callbackFailRate = 0.0;
    }

    /**
     * 后台回调调度器与工作线程池配置。
     */
    @Data
    public static class CallbackExecutorProperties {

        private int schedulerThreads = 2;
        private int corePoolSize = 16;
        private int maxPoolSize = 64;
        private int queueCapacity = 50000;
    }

    /**
     * 供应商侧业务幂等配置。
     */
    @Data
    public static class IdempotencyProperties {

        /** 是否启用业务幂等（关闭后同一 messageId 会重复发送，用于压测前后对照） */
        private boolean enabled = true;

        /** 「发送中」记录的最长存活时间，超时视为抢占者已崩溃，可由后续请求接管 */
        private long staleInFlightMs = 60000L;

        /** 「已受理」记录的保鲜期，需覆盖 MQ 最大重投跨度 */
        private long expireAfterMs = 86400000L;

        /** 过期记录清理间隔 */
        private long cleanupIntervalMs = 60000L;

        /** 重复请求等待在途发送完成的最长时间，与中台 readTimeout 对齐 */
        private long waitTimeoutMs = 5000L;

        /** 等待在途完成时的轮询间隔 */
        private long pollIntervalMs = 100L;
    }
}
