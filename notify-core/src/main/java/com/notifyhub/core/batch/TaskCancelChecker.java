package com.notifyhub.core.batch;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.config.BatchTaskProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;

/**
 * 群发任务撤回标记查询与写入器（Caffeine L1 + Redis L2）。
 *
 * <ul>
 *   <li>L1 已撤回集合（{@code cancelledCache}）：由撤回接口本机直写与 {@code MSG_TASK_CANCEL_TOPIC}
 *       广播消费刷新，命中后纳秒级返回 {@code true}，排空剩余分片期间零 Redis 压力。</li>
 *   <li>L1 进行中短缓存（{@code activeCache}）：正常发送期间避免逐条调用 {@code EXISTS} 冲击 Redis；
 *       触发撤回时由广播毫秒级主动失效，广播异常时最多延迟短 TTL 后自动回源 Redis 收敛。</li>
 *   <li>L2 Redis 撤回键（{@code notify:task:cancel:{taskId}}）：作为跨实例持久化真相源，
 *       写入格式固定为 {@code SET notify:task:cancel:{taskId} 1 EX taskTtlSeconds}。</li>
 * </ul>
 */
@Component
public class TaskCancelChecker {

    public static final String CANCEL_FLAG_VALUE = "1";

    private final StringRedisTemplate stringRedisTemplate;
    private final BatchTaskProperties properties;
    private final Cache<String, Boolean> cancelledCache;
    private final Cache<String, Boolean> activeCache;

    @Autowired
    public TaskCancelChecker(StringRedisTemplate stringRedisTemplate, BatchTaskProperties properties) {
        this(stringRedisTemplate, properties, Ticker.systemTicker());
    }

    TaskCancelChecker(StringRedisTemplate stringRedisTemplate, BatchTaskProperties properties, Ticker ticker) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.properties = properties;
        long maxSize = Math.max(1L, properties.getCancelCacheMaxSize());
        long cancelTtlSeconds = Math.max(1L, properties.getTaskTtlSeconds());
        this.cancelledCache = Caffeine.newBuilder()
                .ticker(ticker)
                .maximumSize(maxSize)
                .expireAfterWrite(Duration.ofSeconds(cancelTtlSeconds))
                .build();
        long negativeTtlMs = properties.getCancelNegativeCacheTtlMs();
        this.activeCache = negativeTtlMs > 0
                ? Caffeine.newBuilder()
                        .ticker(ticker)
                        .maximumSize(maxSize)
                        .expireAfterWrite(Duration.ofMillis(negativeTtlMs))
                        .build()
                : null;
    }

    /**
     * 判断指定群发任务是否已被撤回（优先查本地 Caffeine，未命中时回源 Redis {@code EXISTS}）。
     */
    public boolean isCancelled(String taskId) {
        String normalized = normalize(taskId);
        if (normalized == null) {
            return false;
        }
        if (cancelledCache.getIfPresent(normalized) != null) {
            return true;
        }
        if (activeCache != null && activeCache.getIfPresent(normalized) != null) {
            return false;
        }
        boolean cancelledInRedis = Boolean.TRUE.equals(
                stringRedisTemplate.hasKey(RedisKeys.taskCancelKey(normalized)));
        if (cancelledInRedis) {
            markLocalCancelled(normalized);
            return true;
        }
        if (activeCache != null && cancelledCache.getIfPresent(normalized) == null) {
            activeCache.put(normalized, Boolean.TRUE);
        }
        return false;
    }

    /**
     * 绕过负缓存直接校验任务是否存在撤回标记（用于撤回控制面存在性判定）。
     */
    public boolean hasCancelFlag(String taskId) {
        String normalized = normalize(taskId);
        if (normalized == null) {
            return false;
        }
        if (cancelledCache.getIfPresent(normalized) != null) {
            return true;
        }
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(RedisKeys.taskCancelKey(normalized)));
    }

    /**
     * 在 Redis 持久化撤回标记（{@code SET notify:task:cancel:{taskId} 1 EX taskTtlSeconds}）
     * 并立即刷新本节点 Caffeine 撤回集合。
     *
     * @return {@code true} 表示本次为首次写入撤回标记，{@code false} 表示该任务此前已撤回（幂等重入）
     */
    public boolean markCancelled(String taskId) {
        String normalized = normalize(taskId);
        if (normalized == null) {
            return false;
        }
        String key = RedisKeys.taskCancelKey(normalized);
        Duration ttl = Duration.ofSeconds(Math.max(1L, properties.getTaskTtlSeconds()));
        Boolean created = stringRedisTemplate.opsForValue().setIfAbsent(key, CANCEL_FLAG_VALUE, ttl);
        boolean firstCancel = Boolean.TRUE.equals(created);
        if (!firstCancel) {
            stringRedisTemplate.opsForValue().set(key, CANCEL_FLAG_VALUE, ttl);
        }
        markLocalCancelled(normalized);
        return firstCancel;
    }

    /**
     * 将任务加入本节点 Caffeine 撤回集合并立即失效进行中短缓存（供撤回接口与广播消费者调用）。
     */
    public void markLocalCancelled(String taskId) {
        String normalized = normalize(taskId);
        if (normalized == null) {
            return;
        }
        cancelledCache.put(normalized, Boolean.TRUE);
        if (activeCache != null) {
            activeCache.invalidate(normalized);
        }
    }

    /**
     * 判断本节点 Caffeine 撤回集合中是否已存在该任务（不访问 Redis）。
     */
    public boolean isCancelledLocally(String taskId) {
        String normalized = normalize(taskId);
        return normalized != null && cancelledCache.getIfPresent(normalized) != null;
    }

    /**
     * 清理指定任务在本节点的本地缓存条目（主要用于测试隔离）。
     */
    public void evictLocal(String taskId) {
        String normalized = normalize(taskId);
        if (normalized == null) {
            return;
        }
        cancelledCache.invalidate(normalized);
        if (activeCache != null) {
            activeCache.invalidate(normalized);
        }
    }

    private String normalize(String taskId) {
        return StringUtils.hasText(taskId) ? taskId.trim() : null;
    }
}
