package com.notifyhub.core.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.chain.handler.IdempotencyHandler;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.service.TemplateCacheService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Redis SETNX 并发防重与 MySQL uk_biz_id 双层兜底集成测试（非事务，验证真实多线程并发）。
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class IdempotencyReplayIntegrationTest {

    private static final String BIZ_CONCURRENT = "BIZ_IDEM_IT_CONCURRENT_50";
    private static final String BIZ_RELEASE_RETRY = "BIZ_IDEM_IT_RELEASE_RETRY";
    private static final String BIZ_DB_FALLBACK = "BIZ_IDEM_IT_DB_FALLBACK";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private TemplateCacheService templateCacheService;

    @BeforeEach
    @AfterEach
    void cleanup() {
        stringRedisTemplate.delete(List.of(
                RedisKeys.idempotencyKey(BIZ_CONCURRENT),
                RedisKeys.idempotencyKey(BIZ_RELEASE_RETRY),
                RedisKeys.idempotencyKey(BIZ_DB_FALLBACK)));
        msgRecordMapper.delete(Wrappers.<MsgRecord>lambdaQuery()
                .likeRight(MsgRecord::getBizId, "BIZ_IDEM_IT_"));
        templateCacheService.evictAllLayers("SMS_LOGIN_OTP");
    }

    @Test
    void shouldBlock49Of50ConcurrentSameBizIdRequestsAtRedisSetnx() throws Exception {
        int threads = 50;
        String payload = """
                {
                  "bizId": "%s",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "13800138000",
                  "params": {"code": "888666"}
                }
                """.formatted(BIZ_CONCURRENT);

        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger dupCount = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        MvcResult res = mockMvc.perform(post("/api/v1/messages/send")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(payload))
                                .andExpect(status().isOk())
                                .andReturn();
                        int code = objectMapper.readTree(res.getResponse().getContentAsString())
                                .path("code").asInt();
                        if (code == ErrorCode.SUCCESS.getCode()) {
                            successCount.incrementAndGet();
                        } else if (code == ErrorCode.DUPLICATE_BIZ_ID.getCode()) {
                            dupCount.incrementAndGet();
                        }
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, successCount.get(), "50 并发同 bizId 仅允许 1 条成功");
        assertEquals(49, dupCount.get(), "其余 49 条应被防重拦截返回 4005");
        assertEquals(1L, msgRecordMapper.selectCount(Wrappers.<MsgRecord>lambdaQuery()
                .eq(MsgRecord::getBizId, BIZ_CONCURRENT)));

        String idemKey = RedisKeys.idempotencyKey(BIZ_CONCURRENT);
        assertEquals(IdempotencyHandler.IDEMPOTENCY_FLAG_VALUE, stringRedisTemplate.opsForValue().get(idemKey));
        Long ttl = stringRedisTemplate.getExpire(idemKey);
        assertNotNull(ttl);
        assertTrue(ttl > 86_000L && ttl <= 86_400L, "防重键 TTL 应为 24 小时，实际: " + ttl);
    }

    @Test
    void shouldReleaseIdempotencyKeyOnValidationErrorAndAllowRetryWithSameBizId() throws Exception {
        // 1. 缺参触发 4004，防重键应自动释放
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bizId": "%s",
                                  "templateCode": "SMS_LOGIN_OTP",
                                  "receiver": "13800138000",
                                  "params": {}
                                }
                                """.formatted(BIZ_RELEASE_RETRY)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_VAR_MISSING.getCode()));
        assertFalse(Boolean.TRUE.equals(stringRedisTemplate.hasKey(RedisKeys.idempotencyKey(BIZ_RELEASE_RETRY))));

        // 2. 修正参数后用同一 bizId 重试成功
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bizId": "%s",
                                  "templateCode": "SMS_LOGIN_OTP",
                                  "receiver": "13800138000",
                                  "params": {"code": "123456"}
                                }
                                """.formatted(BIZ_RELEASE_RETRY)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));
        assertTrue(Boolean.TRUE.equals(stringRedisTemplate.hasKey(RedisKeys.idempotencyKey(BIZ_RELEASE_RETRY))));
    }

    @Test
    void shouldFallbackToMySqlUniqueKeyAndRetainRedisKeyAfterRedisExpiry() throws Exception {
        String payload = """
                {
                  "bizId": "%s",
                  "templateCode": "SMS_LOGIN_OTP",
                  "receiver": "13800138000",
                  "params": {"code": "246810"}
                }
                """.formatted(BIZ_DB_FALLBACK);

        // 1. 首次发送成功
        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

        // 2. 模拟 24 小时后 Redis 防重键过期被删，再次重放应由 MySQL uk_biz_id 兜底返回 4005，且保留新写入的 Redis 键
        String idemKey = RedisKeys.idempotencyKey(BIZ_DB_FALLBACK);
        stringRedisTemplate.delete(idemKey);

        mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.DUPLICATE_BIZ_ID.getCode()));
        assertTrue(Boolean.TRUE.equals(stringRedisTemplate.hasKey(idemKey)),
                "DB 唯一索引兜底命中重复后应保留 Redis 防重键挡住后续重放");
    }
}
