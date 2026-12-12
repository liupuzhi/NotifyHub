package com.notifyhub.core.mq;

import com.notifyhub.core.common.RedisKeys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V5 消费端 Redis SETNX 抢占锁集成测试（直连真实 Redis 验证原子抢占、并发唯一赢家与释放重抢）。
 */
@SpringBootTest
@ActiveProfiles("test")
class RedisDispatchClaimGuardTest {

    private static final String MSG_SERIAL = "MSG_REDIS_CLAIM_SERIAL";
    private static final String MSG_CONCURRENT = "MSG_REDIS_CLAIM_CONCURRENT";

    @Autowired
    private RedisDispatchClaimGuard claimGuard;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @BeforeEach
    @AfterEach
    void cleanup() {
        stringRedisTemplate.delete(List.of(
                RedisKeys.dispatchClaimKey(MSG_SERIAL),
                RedisKeys.dispatchClaimKey(MSG_CONCURRENT)));
    }

    @Test
    void shouldClaimBlockDuplicateAndAllowReclaimAfterRelease() {
        assertFalse(claimGuard.isClaimed(MSG_SERIAL));
        assertTrue(claimGuard.tryClaim(MSG_SERIAL));
        assertTrue(claimGuard.isClaimed(MSG_SERIAL));
        assertFalse(claimGuard.tryClaim(MSG_SERIAL), "同一 messageId 重复抢占必须失败");

        Long ttl = stringRedisTemplate.getExpire(RedisKeys.dispatchClaimKey(MSG_SERIAL));
        assertNotNull(ttl);
        assertTrue(ttl > 86_000L && ttl <= 86_400L, "消费抢占锁 TTL 应为 24 小时，实际=" + ttl);

        claimGuard.release(MSG_SERIAL);
        assertFalse(claimGuard.isClaimed(MSG_SERIAL));
        assertTrue(claimGuard.tryClaim(MSG_SERIAL), "释放锁后应允许重试重新抢占");
    }

    @Test
    void shouldAllowOnlyOneWinnerUnderConcurrentClaims() throws Exception {
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger winners = new AtomicInteger();

        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        if (claimGuard.tryClaim(MSG_CONCURRENT)) {
                            winners.incrementAndGet();
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertTrue(done.await(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, winners.get(), "16 线程并发抢占同一 messageId 仅允许 1 个赢家");
    }
}
