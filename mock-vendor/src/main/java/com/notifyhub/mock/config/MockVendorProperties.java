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
}
