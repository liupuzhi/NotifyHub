package com.notifyhub.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 中间态扫尾、消息时效（TTL）与供应商主动反查对账配置。
 */
@Data
@ConfigurationProperties(prefix = "notify.status")
public class StatusReaperProperties {

    /** 10 已受理最长等待时长（秒），超过且未过期则触发补偿重投或高优丢弃 */
    private long acceptedTimeoutSeconds = 300L;

    /** 低优短信/邮件后台自动补投全局最大次数（覆盖 10 滞留、15 邮件、20/45 查无记录与 40 重试耗尽） */
    private int maxAutoRequeueCount = 3;

    /** 低优短信/邮件重试耗尽后后台延迟重投的阶梯退避间隔（秒） */
    private List<Long> autoRetryBackoffSeconds = List.of(60L, 300L, 900L);

    /** 15 发送中最长占用时长（秒），超过说明抢占者失联（短信转 45 立即对账，邮件直接补投） */
    private long sendingTimeoutSeconds = 60L;

    /** 20 通道已受理首次触发主动反查的等待时长（秒），优先等待异步回执到达 */
    private long vendorAcceptedTimeoutSeconds = 180L;

    /** 45 结果未知（读超时 5003）首次发起主动反查前的短缓冲时长（秒） */
    private long unknownInitialQueryDelaySeconds = 30L;

    /** 关闭主动查单（纯 Push 模式）时，45 结果未知等待回执的最长兜底时长（秒），超时保守落 40 */
    private long unknownFallbackTimeoutSeconds = 120L;

    /** 20/45 主动反查最大次数，超过仍未收敛则保守终止追踪并落 40 (5003) */
    private int maxVendorQueryAttempts = 5;

    /** 20/45 主动反查阶梯退避间隔（秒），对应前 maxVendorQueryAttempts - 1 次未收敛后的等待时长 */
    private List<Long> vendorQueryBackoffSeconds = List.of(60L, 300L, 900L, 1800L);

    /** 单轮对账中连续查单网络失败（返回 null）的短路阈值，避免供应商故障时单轮扫表长时间阻塞 */
    private int maxConsecutiveQueryFailures = 5;

    /** 事务回查查无记录时的宽限窗口（秒），窗口内返回 UNKNOWN 防止慢提交被误杀 */
    private long txCheckRollbackGraceSeconds = 30L;

    /** 高优短信默认有效发送时长（秒），验证码等强时效消息过期即弃绝不补发 */
    private long highPriorityDefaultTtlSeconds = 60L;

    /** 低优短信默认有效发送时长（秒） */
    private long lowPriorityDefaultTtlSeconds = 7200L;

    /** 邮件默认有效发送时长（秒） */
    private long emailDefaultTtlSeconds = 7200L;

    /** 单轮扫尾/反查每类状态最多拉取处理的记录数，防故障恢复期全表加载 OOM */
    private int batchSize = 500;

    /** 本地中间态扫尾执行间隔（毫秒） */
    private long reapIntervalMs = 60000L;

    /** 外部供应商主动对账执行间隔（毫秒） */
    private long reconcileIntervalMs = 60000L;

    /** 是否启用向外部供应商发起主动查单对账 */
    private boolean vendorQueryEnabled = true;

    /**
     * 按渠道与优先级计算默认消息有效期（秒）；模板/请求未显式指定时使用。
     */
    public long resolveDefaultTtlSeconds(String channelType, Integer priority) {
        if ("EMAIL".equals(channelType)) {
            return emailDefaultTtlSeconds;
        }
        return Integer.valueOf(1).equals(priority)
                ? highPriorityDefaultTtlSeconds
                : lowPriorityDefaultTtlSeconds;
    }

    /**
     * 根据已完成反查次数（从 1 开始）计算下一次反查的阶梯退避秒数。
     */
    public long resolveNextQueryBackoffSeconds(int completedAttempts) {
        if (vendorQueryBackoffSeconds == null || vendorQueryBackoffSeconds.isEmpty()) {
            return 60L;
        }
        int index = Math.max(0, Math.min(completedAttempts - 1, vendorQueryBackoffSeconds.size() - 1));
        Long seconds = vendorQueryBackoffSeconds.get(index);
        return seconds == null || seconds <= 0 ? 60L : seconds;
    }

    /**
     * 获取第 {@code attemptIndex}（从 0 开始）轮后台自动重投的延迟秒数。
     */
    public long resolveAutoRetryBackoffSeconds(int attemptIndex) {
        if (autoRetryBackoffSeconds == null || autoRetryBackoffSeconds.isEmpty()) {
            return 60L;
        }
        int index = Math.max(0, Math.min(attemptIndex, autoRetryBackoffSeconds.size() - 1));
        Long seconds = autoRetryBackoffSeconds.get(index);
        return seconds == null || seconds <= 0 ? 60L : seconds;
    }

    /**
     * 判断是否为「高优短信（验证码/实时提醒）」：该类消息强时效，失败或超时直接丢弃、绝不进入后台重投。
     */
    public static boolean isHighPrioritySms(String channelType, Integer priority) {
        return "SMS".equals(channelType) && Integer.valueOf(1).equals(priority);
    }

    /**
     * 判断是否为「低优短信或邮件」：该类消息支持全自动后台延迟重投。
     */
    public static boolean isAutoRetryEligible(String channelType, Integer priority) {
        if ("EMAIL".equals(channelType)) {
            return true;
        }
        return "SMS".equals(channelType) && !Integer.valueOf(1).equals(priority);
    }
}
