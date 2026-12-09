package com.notifyhub.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 消息模板多级缓存（Caffeine L1 + Redis L2）配置。
 */
@Data
@ConfigurationProperties(prefix = "notify.template-cache")
public class TemplateCacheProperties {

    /** Caffeine L1 最大缓存模板条目数 */
    private long localMaxSize = 1000L;

    /** Caffeine L1 正常模板写入后过期时长（秒），作为广播异常时的最终一致兜底 */
    private long localTtlSeconds = 300L;

    /** Caffeine L1 空值防穿透条目过期时长（秒） */
    private long localNullTtlSeconds = 30L;

    /** Redis L2 正常模板基础 TTL（秒） */
    private long redisBaseTtlSeconds = 1800L;

    /** Redis L2 随机 TTL 抖动上限（秒），实际 TTL = base + [0, jitter]，防缓存雪崩 */
    private long redisTtlJitterSeconds = 300L;

    /** Redis L2 空值防穿透 TTL（秒） */
    private long redisNullTtlSeconds = 60L;
}
