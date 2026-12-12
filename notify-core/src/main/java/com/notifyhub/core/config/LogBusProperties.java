package com.notifyhub.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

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
}
