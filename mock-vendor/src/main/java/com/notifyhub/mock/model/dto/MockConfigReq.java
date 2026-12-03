package com.notifyhub.mock.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 动态故障注入配置与统计查询请求体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MockConfigReq {

    /** 目标供应商编码：VENDOR_A 或 VENDOR_B */
    private String vendorCode;

    /** 收单接口延迟（毫秒） */
    private Long delayMs;

    /** 收单接口模拟失败概率 [0.0, 1.0] */
    private Double failRate;

    /** 异步回执延迟（毫秒） */
    private Long callbackDelayMs;

    /** 异步回执模拟投递失败概率 [0.0, 1.0] */
    private Double callbackFailRate;

    /**
     * 判断请求中是否包含至少一项待更新配置参数。
     */
    public boolean hasConfigUpdates() {
        return delayMs != null
                || failRate != null
                || callbackDelayMs != null
                || callbackFailRate != null;
    }
}
