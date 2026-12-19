package com.notifyhub.core.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 单个 Resilience4j 熔断器的实时状态与滑动窗口统计面板。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CircuitBreakerStatusResp {

    /** 熔断器名称（如 vendorA） */
    private String name;

    /** 当前状态：CLOSED / OPEN / HALF_OPEN / DISABLED / FORCED_OPEN / METRICS_ONLY */
    private String state;

    /** 滑动窗口失败率百分比（样本不足最小调用数时为 -1.0） */
    private float failureRate;

    /** 滑动窗口慢调用比例百分比（样本不足最小调用数时为 -1.0） */
    private float slowCallRate;

    /** 滑动窗口内已缓冲的总调用数 */
    private int bufferedCalls;

    /** 滑动窗口内成功调用数 */
    private int successfulCalls;

    /** 滑动窗口内失败调用数 */
    private int failedCalls;

    /** 滑动窗口内慢调用总数 */
    private int slowCalls;

    /** 滑动窗口内慢成功调用数 */
    private int slowSuccessfulCalls;

    /** 滑动窗口内慢失败调用数 */
    private int slowFailedCalls;

    /** 熔断状态下被直接拒绝的调用数 */
    private long notPermittedCalls;

    /** 滑动窗口类型（COUNT_BASED / TIME_BASED） */
    private String slidingWindowType;

    /** 滑动窗口大小 */
    private int slidingWindowSize;

    /** 计算比率所需的最小调用数 */
    private int minimumNumberOfCalls;

    /** 失败率熔断阈值（百分比） */
    private float failureRateThreshold;

    /** 慢调用比例熔断阈值（百分比） */
    private float slowCallRateThreshold;

    /** 慢调用判定耗时阈值（毫秒） */
    private long slowCallDurationThresholdMs;

    /** HALF_OPEN 状态下允许放行的探测请求数 */
    private int permittedNumberOfCallsInHalfOpenState;

    /** OPEN 熔断冷却时长（毫秒），用于前端倒计时展示 */
    private long waitDurationInOpenStateMs;

    /** 最近一次进入 OPEN 状态的时间戳（epoch ms），非 OPEN 时为 null */
    private Long openedAtEpochMs;

    /** 滑动窗口最近调用结果序列（SUCCESS / SLOW_SUCCESS / FAILURE / SLOW_FAILURE），供 20 格点阵直出 */
    private List<String> recentCallOutcomes;
}
