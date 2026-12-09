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

    /** 10 已受理最长等待时长（秒），超过且未过期则触发补偿重投 */
    private long acceptedTimeoutSeconds = 300L;

    /** 低优短信/邮件后台自动补投最大次数（涵盖 10 滞留、15/45 异常与 40 重试耗尽） */
    private int maxAcceptedRequeueCount = 3;

    /** 低优短信/邮件重试耗尽后后台延迟重投的阶梯退避间隔（秒） */
    private List<Long> autoRetryBackoffSeconds = List.of(60L, 300L, 900L);

    /** 15 发送中最长占用时长（秒），超过说明抢占者失联，转 45 结果未知 */
    private long sendingTimeoutSeconds = 60L;

    /** 20 通道已受理首次触发主动反查的等待时长（秒） */
    private long vendorAcceptedTimeoutSeconds = 180L;

    /** 20 主动反查最大次数，超过仍为 PENDING 则标记人工介入并停止高频轮询 */
    private int maxVendorQueryAttempts = 5;

    /** 20 主动反查阶梯退避间隔（秒），超出列表长度时取末项 */
    private List<Long> vendorQueryBackoffSeconds = List.of(60L, 300L, 900L, 1800L, 3600L);

    /** 45 结果未知最长等待时长（秒），到期前先主动反查再决定收敛方向 */
    private long unknownTimeoutSeconds = 120L;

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

    /** 定时扫尾执行间隔（毫秒） */
    private long reapIntervalMs = 60000L;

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
     * 判断是否为「高优短信（验证码/实时提醒）」：该类消息强时效，失败或超时直接丢弃、绝不进入后台重投或人工补发。
     */
    public static boolean isHighPrioritySms(String channelType, Integer priority) {
        return "SMS".equals(channelType) && Integer.valueOf(1).equals(priority);
    }

    /**
     * 判断是否为「低优短信或邮件」：该类消息支持全自动后台延迟重投，无需人工兜底。
     */
    public static boolean isAutoRetryEligible(String channelType, Integer priority) {
        if ("EMAIL".equals(channelType)) {
            return true;
        }
        return "SMS".equals(channelType) && !Integer.valueOf(1).equals(priority);
    }
}
