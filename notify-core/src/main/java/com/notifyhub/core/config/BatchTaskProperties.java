package com.notifyhub.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 大流量人群包流式群发任务配置。
 */
@Data
@ConfigurationProperties(prefix = "notify.batch")
public class BatchTaskProperties {

    /** 每批投递至 RocketMQ 的最大消息条数 */
    private int chunkSize = 500;

    /** 后台流式读取核心线程数 */
    private int corePoolSize = 2;

    /** 后台流式读取最大线程数 */
    private int maxPoolSize = 4;

    /** 后台任务等待队列容量 */
    private int queueCapacity = 32;

    /** Redis 中任务状态与撤回标记的保留时长（秒） */
    private long taskTtlSeconds = 86400L;

    /** 流式读取时每隔多少行轮询一次撤回标记 */
    private int cancelCheckIntervalLines = 100;

    /** 本地 Caffeine 撤回集合最大容量 */
    private long cancelCacheMaxSize = 10_000L;

    /**
     * 本地 Caffeine 非撤回态短缓存时长（毫秒），0 表示每次未命中撤回集都直查 Redis。
     * 正常消费期间可将高频 Redis EXISTS 降为每节点每秒数次；触发撤回时由广播毫秒级失效，
     * 广播异常时最多延迟本时长后自动回源 Redis 收敛。
     */
    private long cancelNegativeCacheTtlMs = 500L;
}
