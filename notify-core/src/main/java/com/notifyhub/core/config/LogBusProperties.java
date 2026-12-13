package com.notifyhub.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * V5 MQ 异步日志总线配置（控制主链路写库切换、消费端 Redis 抢占锁与乱序演练参数）。
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "notify.log-bus")
public class LogBusProperties {

    /**
     * 是否启用 V5 MQ 日志总线异步落库。
     * <ul>
     *   <li>{@code true}：发送入口、消费外发与回执不再同步写 {@code msg_record}，统一投递 {@code MSG_LOG_TOPIC}；</li>
     *   <li>{@code false}：走 V4 同步直写路径，供 5.2 消费者落地前兜底及 5.3 压测对照组一键切换。</li>
     * </ul>
     */
    private boolean enabled = false;

    /** 消费端 Redis SETNX 抢占锁 TTL（小时），需覆盖 RocketMQ 重投窗口与群发消费周期 */
    private long claimLockTtlHours = 24L;

    /** 投递 MSG_LOG_TOPIC 同步发送超时时间（毫秒） */
    private long sendTimeoutMs = 3000L;

    /**
     * 5.3 乱序演练开关：短信外发成功后上报 {@code 20 通道已受理} 事件前的人为延迟（毫秒，默认 0 关闭）。
     * 用于免改业务代码复现「30 已送达回调先于 20 通道已受理到达数据库」的乱序场景。
     */
    private long vendorAcceptedEventDelayMs = 0L;

    /** 日志归档攒批消费者组（与业务发送消费组物理隔离） */
    private String archiveConsumerGroup = "notify-core-log-archive-group";

    /** 本地缓冲攒满多少条有效流水事件触发一次刷盘 */
    private int archiveBatchSize = 100;

    /** 首条事件进入本地缓冲后最长等待多久触发一次刷盘（毫秒） */
    private long archiveFlushIntervalMs = 500L;

    /** RocketMQ LitePullConsumer 单次向 Broker 批量拉取消息条数上限 */
    private int archivePullBatchSize = 32;

    /** 单次 poll 阻塞切片超时时间（毫秒），兼顾空闲停机响应与 500ms 刷盘窗口对齐 */
    private long archivePollTimeoutMs = 100L;

    /** 刷盘落库异常时的基础退避重试间隔（毫秒），期间不提交消费位点 */
    private long archiveFlushRetryBackoffMs = 500L;

    /** 连续刷盘失败时的最大指数退避上限（毫秒） */
    private long archiveMaxFlushRetryBackoffMs = 5000L;

    /** 优雅停机时等待排空本地缓冲并提交消费位点的最大时长（毫秒） */
    private long archiveShutdownTimeoutMs = 5000L;

    /** 跨批次乱序推进事件（初始流水尚未落库）最大延迟重投次数，超过后告警丢弃防死循环 */
    private int archiveMaxOutOfOrderRedeliveries = 3;

    /** 跨批次乱序推进事件阶梯延迟重投的 RocketMQ delayLevel（1=1s, 2=5s, 3=10s） */
    private List<Integer> archiveOutOfOrderDelayLevels = List.of(1, 2, 3);

    /**
     * 根据当前已重投次数（从 0 开始）解析下一次跨批次乱序兜底重投的 RocketMQ 延迟级别（最小为 1 即 1s）。
     */
    public int resolveOutOfOrderDelayLevel(int currentRedeliveryCount) {
        if (archiveOutOfOrderDelayLevels == null || archiveOutOfOrderDelayLevels.isEmpty()) {
            return 1;
        }
        int index = Math.max(0, Math.min(currentRedeliveryCount, archiveOutOfOrderDelayLevels.size() - 1));
        Integer level = archiveOutOfOrderDelayLevels.get(index);
        return level == null || level < 1 ? 1 : level;
    }
}
