package com.notifyhub.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.github.benmanes.caffeine.cache.Ticker;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.config.TemplateCacheProperties;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.entity.MsgTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TemplateCacheServiceTest {

    private MsgTemplateMapper msgTemplateMapper;
    private StringRedisTemplate stringRedisTemplate;
    private ValueOperations<String, String> valueOperations;
    private ObjectMapper objectMapper;
    private TemplateCacheProperties properties;
    private AtomicLong nanos;
    private TemplateCacheService cacheService;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        msgTemplateMapper = mock(MsgTemplateMapper.class);
        stringRedisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());

        properties = new TemplateCacheProperties();
        properties.setLocalMaxSize(100L);
        properties.setLocalTtlSeconds(300L);
        properties.setLocalNullTtlSeconds(30L);
        properties.setRedisBaseTtlSeconds(1800L);
        properties.setRedisTtlJitterSeconds(300L);
        properties.setRedisNullTtlSeconds(60L);

        nanos = new AtomicLong(0L);
        Ticker fakeTicker = nanos::get;
        cacheService = new TemplateCacheService(
                msgTemplateMapper, stringRedisTemplate, objectMapper, properties, fakeTicker);
    }

    private MsgTemplate sampleTemplate(String code, String content) {
        return MsgTemplate.builder()
                .id(1L)
                .templateCode(code)
                .channelType("SMS")
                .priority(1)
                .content(content)
                .status(1)
                .createTime(LocalDateTime.of(2026, 12, 9, 10, 0, 0))
                .updateTime(LocalDateTime.of(2026, 12, 9, 10, 0, 0))
                .build();
    }

    @Test
    void shouldLoadL3ToL2WithRandomTtlAndServeSubsequentReadsFromL1() {
        String code = "SMS_LOGIN_OTP";
        String key = RedisKeys.templateCacheKey(code);
        MsgTemplate dbTemplate = sampleTemplate(code, "旧文案 ${code}");
        when(valueOperations.get(key)).thenReturn(null);
        when(msgTemplateMapper.selectByTemplateCode(code)).thenReturn(dbTemplate);

        // 首次冷读穿透至 DB 并回填 Redis 与本地 Caffeine
        MsgTemplate first = cacheService.getByTemplateCode(" " + code + " ");
        assertNotNull(first);
        assertEquals("旧文案 ${code}", first.getContent());
        assertTrue(cacheService.isCachedLocally(code));

        // 连续再读 10 次全部命中 L1，不访问 Redis 也不访问 MySQL
        for (int i = 0; i < 10; i++) {
            MsgTemplate hit = cacheService.getByTemplateCode(code);
            assertEquals("旧文案 ${code}", hit.getContent());
        }
        verify(valueOperations, times(1)).get(key);
        verify(msgTemplateMapper, times(1)).selectByTemplateCode(code);

        ArgumentCaptor<Duration> ttlCaptor = ArgumentCaptor.forClass(Duration.class);
        verify(valueOperations, times(1)).set(eq(key), anyString(), ttlCaptor.capture());
        long ttlSec = ttlCaptor.getValue().getSeconds();
        assertTrue(ttlSec >= 1800L && ttlSec <= 2100L, "Redis 随机 TTL 应在 [1800, 2100]，实际: " + ttlSec);
    }

    @Test
    void shouldReadUpdatedTemplateFromRedisL2AfterLocalInvalidationWithoutHittingMySql() throws Exception {
        String code = "SMS_HOT_REFRESH";
        String key = RedisKeys.templateCacheKey(code);
        MsgTemplate oldTpl = sampleTemplate(code, "V1 文案 ${code}");
        MsgTemplate newTpl = sampleTemplate(code, "V2 文案 ${code}");
        String newJson = objectMapper.writeValueAsString(newTpl);

        when(valueOperations.get(key)).thenReturn(null).thenReturn(newJson);
        when(msgTemplateMapper.selectByTemplateCode(code)).thenReturn(oldTpl);

        // 预热 L1
        assertEquals("V1 文案 ${code}", cacheService.getByTemplateCode(code).getContent());

        // 模拟收到广播后精准失效本地 L1，再次查询应直接命中 Redis L2 新版，不打 MySQL
        cacheService.invalidateLocal(code);
        assertFalse(cacheService.isCachedLocally(code));

        MsgTemplate refreshed = cacheService.getByTemplateCode(code);
        assertNotNull(refreshed);
        assertEquals("V2 文案 ${code}", refreshed.getContent());
        verify(msgTemplateMapper, times(1)).selectByTemplateCode(code);
        verify(valueOperations, times(2)).get(key);
    }

    @Test
    void shouldCacheNullSentinelInL1AndL2ToPreventPenetration() {
        String code = "SMS_MISSING_PENETRATION";
        String key = RedisKeys.templateCacheKey(code);
        when(valueOperations.get(key))
                .thenReturn(null)
                .thenReturn(TemplateCacheService.NULL_SENTINEL);
        when(msgTemplateMapper.selectByTemplateCode(code)).thenReturn(null);

        // 首次查 DB 不存在 -> 写空值占位符到 Redis L2（60s）与 Caffeine L1（30s）
        assertNull(cacheService.getByTemplateCode(code));
        verify(valueOperations).set(key, TemplateCacheService.NULL_SENTINEL, Duration.ofSeconds(60L));

        // 30s 内再次查询全部命中 L1 空值缓存，不访问 Redis 与 DB
        for (int i = 0; i < 5; i++) {
            assertNull(cacheService.getByTemplateCode(code));
        }
        verify(valueOperations, times(1)).get(key);
        verify(msgTemplateMapper, times(1)).selectByTemplateCode(code);

        // 推进虚拟时钟超过 L1 空值 TTL（31s），L1 过期回源 Redis L2 命中 __NULL__，依然不打 MySQL
        nanos.addAndGet(TimeUnit.SECONDS.toNanos(31L));
        assertNull(cacheService.getByTemplateCode(code));
        verify(valueOperations, times(2)).get(key);
        verify(msgTemplateMapper, times(1)).selectByTemplateCode(code);
    }

    @Test
    void shouldRefreshRedisAndInvalidateLocalAfterDbWrite() {
        String code = "SMS_WRITE_SYNC";
        String key = RedisKeys.templateCacheKey(code);
        MsgTemplate oldTpl = sampleTemplate(code, "旧内容");
        MsgTemplate newTpl = sampleTemplate(code, "新内容");
        when(valueOperations.get(key)).thenReturn(null);
        when(msgTemplateMapper.selectByTemplateCode(code)).thenReturn(oldTpl);

        // 先预热 L1
        assertEquals("旧内容", cacheService.getByTemplateCode(code).getContent());
        assertTrue(cacheService.isCachedLocally(code));

        // 写库后刷新 L2 并失效本机 L1
        cacheService.refreshAfterDbWrite(newTpl);
        assertFalse(cacheService.isCachedLocally(code));
        verify(valueOperations, times(2)).set(eq(key), anyString(), any(Duration.class));
    }

    @Test
    void shouldFallbackToMySqlWhenRedisUnavailableOrCorrupted() {
        String code = "SMS_REDIS_DEGRADE";
        String key = RedisKeys.templateCacheKey(code);
        MsgTemplate dbTpl = sampleTemplate(code, "降级兜底文案");

        // 场景1：Redis 抛异常时自动降级直读 DB
        when(valueOperations.get(key)).thenThrow(new RuntimeException("redis timeout"));
        when(msgTemplateMapper.selectByTemplateCode(code)).thenReturn(dbTpl);

        MsgTemplate degraded = cacheService.getByTemplateCode(code);
        assertNotNull(degraded);
        assertEquals("降级兜底文案", degraded.getContent());

        // 场景2：Redis 存有损坏 JSON 时删脏键并回源 DB 重建
        cacheService.invalidateLocal(code);
        doReturn("{broken-json").when(valueOperations).get(key);
        MsgTemplate rebuilt = cacheService.getByTemplateCode(code);
        assertNotNull(rebuilt);
        verify(stringRedisTemplate).delete(key);

        // 场景3：refreshAfterDbWrite 写 Redis 异常时删除旧键并仍失效 L1
        doThrow(new RuntimeException("redis write err"))
                .when(valueOperations).set(eq(key), anyString(), any(Duration.class));
        cacheService.refreshAfterDbWrite(dbTpl);
        assertFalse(cacheService.isCachedLocally(code));
        verify(stringRedisTemplate, times(2)).delete(key);

        // 空白编码安全返回 null
        assertNull(cacheService.getByTemplateCode("  "));
        verify(msgTemplateMapper, never()).selectByTemplateCode("  ");
    }
}
