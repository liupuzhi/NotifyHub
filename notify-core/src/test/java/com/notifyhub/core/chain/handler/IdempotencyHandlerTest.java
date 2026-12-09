package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.model.dto.MessageSendReq;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IdempotencyHandlerTest {

    private StringRedisTemplate stringRedisTemplate;
    private ValueOperations<String, String> valueOperations;
    private IdempotencyHandler handler;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        stringRedisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        handler = new IdempotencyHandler(stringRedisTemplate, 24L);
    }

    @Test
    void shouldAcquireKeyProceedAndRetainKeyOnSuccess() {
        String key = RedisKeys.idempotencyKey("BIZ_OK_1");
        when(valueOperations.setIfAbsent(key, "1", Duration.ofHours(24))).thenReturn(true);

        AtomicBoolean nextCalled = new AtomicBoolean(false);
        handler.next(new SendHandler() {
            @Override
            protected void doHandle(SendContext context) {
                nextCalled.set(true);
            }
        });

        handler.handle(contextOf("BIZ_OK_1"));

        assertTrue(nextCalled.get());
        verify(valueOperations).setIfAbsent(key, "1", Duration.ofHours(24));
        verify(stringRedisTemplate, never()).delete(anyString());
    }

    @Test
    void shouldRejectDuplicateBizIdBeforeDownstreamHandlers() {
        String key = RedisKeys.idempotencyKey("BIZ_DUP_1");
        when(valueOperations.setIfAbsent(key, "1", Duration.ofHours(24))).thenReturn(false);

        AtomicBoolean nextCalled = new AtomicBoolean(false);
        handler.next(new SendHandler() {
            @Override
            protected void doHandle(SendContext context) {
                nextCalled.set(true);
            }
        });

        BizException ex = assertThrows(BizException.class, () -> handler.handle(contextOf("BIZ_DUP_1")));
        assertEquals(ErrorCode.DUPLICATE_BIZ_ID.getCode(), ex.getCode());
        assertFalse(nextCalled.get());
        verify(stringRedisTemplate, never()).delete(anyString());
    }

    @Test
    void shouldReleaseKeyWhenDownstreamInterceptsOrFailsSoCallerCanRetry() {
        String key = RedisKeys.idempotencyKey("BIZ_RETRY_1");
        when(valueOperations.setIfAbsent(key, "1", Duration.ofHours(24))).thenReturn(true);

        handler.next(new SendHandler() {
            @Override
            protected void doHandle(SendContext context) {
                throw new BizException(ErrorCode.BLACKLIST_INTERCEPTED);
            }
        });

        BizException ex = assertThrows(BizException.class, () -> handler.handle(contextOf("BIZ_RETRY_1")));
        assertEquals(ErrorCode.BLACKLIST_INTERCEPTED.getCode(), ex.getCode());
        verify(stringRedisTemplate).delete(key);
    }

    @Test
    void shouldKeepKeyWhenDownstreamReportsDuplicateBizIdFromMySqlFallback() {
        String key = RedisKeys.idempotencyKey("BIZ_DB_DUP_1");
        when(valueOperations.setIfAbsent(key, "1", Duration.ofHours(24))).thenReturn(true);

        handler.next(new SendHandler() {
            @Override
            protected void doHandle(SendContext context) {
                throw new BizException(ErrorCode.DUPLICATE_BIZ_ID);
            }
        });

        BizException ex = assertThrows(BizException.class, () -> handler.handle(contextOf("BIZ_DB_DUP_1")));
        assertEquals(ErrorCode.DUPLICATE_BIZ_ID.getCode(), ex.getCode());
        verify(stringRedisTemplate, never()).delete(anyString());
    }

    @Test
    void shouldDegradeToDownstreamMySqlUniqueKeyWhenRedisUnavailable() {
        String key = RedisKeys.idempotencyKey("BIZ_REDIS_DOWN_1");
        when(valueOperations.setIfAbsent(key, "1", Duration.ofHours(24)))
                .thenThrow(new RuntimeException("redis timeout"));

        AtomicBoolean nextCalled = new AtomicBoolean(false);
        handler.next(new SendHandler() {
            @Override
            protected void doHandle(SendContext context) {
                nextCalled.set(true);
            }
        });

        handler.handle(contextOf("BIZ_REDIS_DOWN_1"));

        assertTrue(nextCalled.get());
        verify(stringRedisTemplate, never()).delete(anyString());
    }

    private SendContext contextOf(String bizId) {
        MessageSendReq req = new MessageSendReq();
        req.setBizId(bizId);
        SendContext ctx = new SendContext(req);
        ctx.setBizId(bizId);
        return ctx;
    }
}
