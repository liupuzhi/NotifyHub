package com.notifyhub.core.batch;

import com.github.benmanes.caffeine.cache.Ticker;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.config.BatchTaskProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TaskCancelCheckerTest {

    private StringRedisTemplate stringRedisTemplate;
    private ValueOperations<String, String> valueOperations;
    private BatchTaskProperties properties;
    private AtomicLong nanos;
    private Ticker fakeTicker;
    private TaskCancelChecker checker;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        stringRedisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        properties = new BatchTaskProperties();
        properties.setTaskTtlSeconds(86400L);
        properties.setCancelCacheMaxSize(1000L);
        properties.setCancelNegativeCacheTtlMs(500L);

        nanos = new AtomicLong(0L);
        fakeTicker = nanos::get;
        checker = new TaskCancelChecker(stringRedisTemplate, properties, fakeTicker);
    }

    @Test
    void shouldReturnTrueFromLocalCacheWithoutHittingRedisAfterLocalMark() {
        checker.markLocalCancelled("TASK_LOCAL_1");

        assertTrue(checker.isCancelledLocally("TASK_LOCAL_1"));
        assertTrue(checker.isCancelled("TASK_LOCAL_1"));
        assertTrue(checker.isCancelled("TASK_LOCAL_1"));
        verify(stringRedisTemplate, never()).hasKey(RedisKeys.taskCancelKey("TASK_LOCAL_1"));
    }

    @Test
    void shouldCacheNonCancelledStatusBrieflyAndPenetrateImmediatelyOnBroadcast() {
        String taskId = "TASK_ACTIVE_1";
        String cancelKey = RedisKeys.taskCancelKey(taskId);
        when(stringRedisTemplate.hasKey(cancelKey)).thenReturn(false);

        // 连续查询 5 次，短负缓存内仅回源 Redis 1 次
        for (int i = 0; i < 5; i++) {
            assertFalse(checker.isCancelled(taskId));
        }
        verify(stringRedisTemplate, times(1)).hasKey(cancelKey);

        // 广播到达立即刷新本地撤回集，无需等待短负缓存过期即可命中 true
        checker.markLocalCancelled(taskId);
        assertTrue(checker.isCancelled(taskId));
        verify(stringRedisTemplate, times(1)).hasKey(cancelKey);
    }

    @Test
    void shouldFallbackToRedisAfterNegativeCacheExpiresWhenBroadcastMissed() {
        String taskId = "TASK_FALLBACK_1";
        String cancelKey = RedisKeys.taskCancelKey(taskId);
        when(stringRedisTemplate.hasKey(cancelKey)).thenReturn(false);

        assertFalse(checker.isCancelled(taskId));

        // 模拟远端写入 Redis 撤回键但本节点未收到广播
        when(stringRedisTemplate.hasKey(cancelKey)).thenReturn(true);
        assertFalse(checker.isCancelled(taskId), "短负缓存未过期前仍走本地缓存");

        // 推进虚拟时钟超过 500ms 短负缓存 TTL，自动回源 Redis 并回填本地撤回集
        nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(501L));
        assertTrue(checker.isCancelled(taskId));
        assertTrue(checker.isCancelledLocally(taskId));

        // 后续查询直接命中本地撤回集，不再访问 Redis
        assertTrue(checker.isCancelled(taskId));
        verify(stringRedisTemplate, times(2)).hasKey(cancelKey);
    }

    @Test
    void shouldPersistRedisFlagWithTtlAndBeIdempotentOnMarkCancelled() {
        String taskId = "TASK_MARK_1";
        String cancelKey = RedisKeys.taskCancelKey(taskId);
        Duration expectedTtl = Duration.ofSeconds(86400L);

        when(valueOperations.setIfAbsent(cancelKey, TaskCancelChecker.CANCEL_FLAG_VALUE, expectedTtl))
                .thenReturn(true)
                .thenReturn(false);

        assertTrue(checker.markCancelled(taskId));
        assertTrue(checker.isCancelledLocally(taskId));
        verify(valueOperations, times(1)).setIfAbsent(cancelKey, "1", expectedTtl);
        verify(valueOperations, never()).set(cancelKey, "1", expectedTtl);

        // 第二次调用幂等返回 false 并刷新值与 TTL
        assertFalse(checker.markCancelled(taskId));
        verify(valueOperations, times(1)).set(cancelKey, "1", expectedTtl);
    }

    @Test
    void shouldBypassNegativeCacheWhenDisabledAndHandleBlankTaskId() {
        properties.setCancelNegativeCacheTtlMs(0L);
        TaskCancelChecker noNegCacheChecker = new TaskCancelChecker(stringRedisTemplate, properties, fakeTicker);

        String taskId = "TASK_NO_NEG";
        String cancelKey = RedisKeys.taskCancelKey(taskId);
        when(stringRedisTemplate.hasKey(cancelKey)).thenReturn(false);

        assertFalse(noNegCacheChecker.isCancelled(taskId));
        assertFalse(noNegCacheChecker.isCancelled(taskId));
        verify(stringRedisTemplate, times(2)).hasKey(cancelKey);

        assertFalse(noNegCacheChecker.isCancelled(null));
        assertFalse(noNegCacheChecker.isCancelled("   "));
        assertFalse(noNegCacheChecker.markCancelled("  "));
    }
}
