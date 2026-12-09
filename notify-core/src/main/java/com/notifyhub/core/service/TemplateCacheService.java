package com.notifyhub.core.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.Ticker;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.config.TemplateCacheProperties;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.entity.MsgTemplate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * 消息模板多级缓存服务：Caffeine (L1) → Redis (L2) → MySQL (L3)。
 *
 * <ul>
 *   <li><b>L1 Caffeine</b>：{@code maximumSize} + 分级写入过期（正常模板与空值防穿透独立 TTL），
 *       通过 {@link Cache#get(Object, java.util.function.Function)} 合并同 Key 并发回源请求。</li>
 *   <li><b>L2 Redis</b>：JSON 序列化 + 随机 TTL（{@code base + [0, jitter]}）防缓存雪崩，
 *       不存在的模板写入短 TTL 空值占位符 {@link #NULL_SENTINEL} 防缓存穿透。</li>
 *   <li><b>热更新一致性</b>：后台修改/新增模板更新 DB 与 Redis 后，通过
 *       {@code MSG_TEMPLATE_REFRESH_TOPIC} 广播调用各节点 {@link #invalidateLocal(String)} 精准失效 L1。</li>
 * </ul>
 */
@Slf4j
@Service
public class TemplateCacheService {

    /** Redis L2 空值防穿透占位符 */
    public static final String NULL_SENTINEL = "__NULL__";

    private final MsgTemplateMapper msgTemplateMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final TemplateCacheProperties properties;
    private final Cache<String, Optional<MsgTemplate>> localCache;

    @Autowired
    public TemplateCacheService(
            MsgTemplateMapper msgTemplateMapper,
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper,
            TemplateCacheProperties properties) {
        this(msgTemplateMapper, stringRedisTemplate, objectMapper, properties, Ticker.systemTicker());
    }

    TemplateCacheService(
            MsgTemplateMapper msgTemplateMapper,
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper,
            TemplateCacheProperties properties,
            Ticker ticker) {
        this.msgTemplateMapper = msgTemplateMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;

        long localTtlNanos = TimeUnit.SECONDS.toNanos(Math.max(1L, properties.getLocalTtlSeconds()));
        long localNullTtlNanos = TimeUnit.SECONDS.toNanos(Math.max(1L, properties.getLocalNullTtlSeconds()));
        this.localCache = Caffeine.newBuilder()
                .ticker(ticker)
                .maximumSize(Math.max(1L, properties.getLocalMaxSize()))
                .expireAfter(new Expiry<String, Optional<MsgTemplate>>() {
                    @Override
                    public long expireAfterCreate(String key, Optional<MsgTemplate> value, long currentTime) {
                        return value.isPresent() ? localTtlNanos : localNullTtlNanos;
                    }

                    @Override
                    public long expireAfterUpdate(String key, Optional<MsgTemplate> value,
                                                  long currentTime, long currentDuration) {
                        return value.isPresent() ? localTtlNanos : localNullTtlNanos;
                    }

                    @Override
                    public long expireAfterRead(String key, Optional<MsgTemplate> value,
                                                long currentTime, long currentDuration) {
                        return currentDuration;
                    }
                })
                .build();
    }

    /**
     * 按模板编码查询模板（依次穿透 Caffeine L1 → Redis L2 → MySQL L3）。
     */
    public MsgTemplate getByTemplateCode(String templateCode) {
        String normalized = normalize(templateCode);
        if (normalized == null) {
            return null;
        }
        Optional<MsgTemplate> cached = localCache.get(normalized, this::loadFromRedisOrDb);
        return cached == null ? null : cached.orElse(null);
    }

    /**
     * 后台新增或修改模板写库成功后同步刷新 Redis L2 并精准失效本节点 Caffeine L1。
     */
    public void refreshAfterDbWrite(MsgTemplate template) {
        if (template == null) {
            return;
        }
        String normalized = normalize(template.getTemplateCode());
        if (normalized == null) {
            return;
        }
        String key = RedisKeys.templateCacheKey(normalized);
        try {
            String payload = objectMapper.writeValueAsString(template);
            stringRedisTemplate.opsForValue().set(key, payload, randomRedisTtl());
        } catch (JsonProcessingException | RuntimeException ex) {
            log.error("[ALERT] 模板变更回写 Redis L2 缓存失败，尝试删除旧键避免脏读: templateCode={}, error={}",
                    normalized, ex.getMessage(), ex);
            deleteRedisQuietly(key);
        }
        invalidateLocal(normalized);
    }

    /**
     * 精准失效本节点 Caffeine L1 中的指定模板（供广播消费者与写路径调用）。
     */
    public void invalidateLocal(String templateCode) {
        String normalized = normalize(templateCode);
        if (normalized == null) {
            return;
        }
        localCache.invalidate(normalized);
    }

    /**
     * 判断本节点 Caffeine L1 中是否存在该模板条目（含空值占位符）。
     */
    public boolean isCachedLocally(String templateCode) {
        String normalized = normalize(templateCode);
        return normalized != null && localCache.getIfPresent(normalized) != null;
    }

    /**
     * 同时清理指定模板的本地 L1 与 Redis L2 缓存（主要用于测试隔离）。
     */
    public void evictAllLayers(String... templateCodes) {
        if (templateCodes == null) {
            return;
        }
        for (String code : templateCodes) {
            String normalized = normalize(code);
            if (normalized != null) {
                localCache.invalidate(normalized);
                deleteRedisQuietly(RedisKeys.templateCacheKey(normalized));
            }
        }
    }

    private Optional<MsgTemplate> loadFromRedisOrDb(String templateCode) {
        String key = RedisKeys.templateCacheKey(templateCode);
        String redisVal = readRedisQuietly(key);
        if (NULL_SENTINEL.equals(redisVal)) {
            return Optional.empty();
        }
        if (redisVal != null) {
            try {
                MsgTemplate parsed = objectMapper.readValue(redisVal, MsgTemplate.class);
                if (parsed != null) {
                    return Optional.of(parsed);
                }
            } catch (JsonProcessingException ex) {
                log.warn("模板 Redis L2 缓存反序列化失败，回源 DB 重建: templateCode={}, error={}",
                        templateCode, ex.getMessage());
                deleteRedisQuietly(key);
            }
        }

        MsgTemplate fromDb = msgTemplateMapper.selectByTemplateCode(templateCode);
        if (fromDb != null) {
            writeTemplateToRedisQuietly(key, fromDb);
            return Optional.of(fromDb);
        }

        writeNullToRedisQuietly(key);
        return Optional.empty();
    }

    private String readRedisQuietly(String key) {
        try {
            return stringRedisTemplate.opsForValue().get(key);
        } catch (RuntimeException ex) {
            log.warn("读取模板 Redis L2 缓存异常，降级回源 MySQL: key={}, error={}", key, ex.getMessage());
            return null;
        }
    }

    private void writeTemplateToRedisQuietly(String key, MsgTemplate template) {
        try {
            String payload = objectMapper.writeValueAsString(template);
            stringRedisTemplate.opsForValue().set(key, payload, randomRedisTtl());
        } catch (JsonProcessingException | RuntimeException ex) {
            log.warn("回填模板 Redis L2 缓存失败: key={}, error={}", key, ex.getMessage());
        }
    }

    private void writeNullToRedisQuietly(String key) {
        try {
            Duration nullTtl = Duration.ofSeconds(Math.max(1L, properties.getRedisNullTtlSeconds()));
            stringRedisTemplate.opsForValue().set(key, NULL_SENTINEL, nullTtl);
        } catch (RuntimeException ex) {
            log.warn("回填模板空值占位符至 Redis 失败: key={}, error={}", key, ex.getMessage());
        }
    }

    private void deleteRedisQuietly(String key) {
        try {
            stringRedisTemplate.delete(key);
        } catch (RuntimeException ex) {
            log.warn("清理模板 Redis L2 缓存键失败: key={}, error={}", key, ex.getMessage());
        }
    }

    private Duration randomRedisTtl() {
        long base = Math.max(1L, properties.getRedisBaseTtlSeconds());
        long jitterBound = Math.max(0L, properties.getRedisTtlJitterSeconds());
        long jitter = jitterBound > 0 ? ThreadLocalRandom.current().nextLong(jitterBound + 1) : 0L;
        return Duration.ofSeconds(base + jitter);
    }

    private String normalize(String templateCode) {
        return StringUtils.hasText(templateCode) ? templateCode.trim() : null;
    }
}
