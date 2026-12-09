package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.RedisKeys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 节点 2：基于 Redis {@code SETNX} 的单条请求轻量防重（Key: {@code notify:idem:{bizId}}）。
 *
 * <ul>
 *   <li>在查模板、风控与写库之前直接挡住并发重复 {@code bizId}，避免打穿 MySQL 触发 {@code DuplicateKeyException}。</li>
 *   <li>下游校验/风控拦截或写库回滚失败时主动释放防重键，允许上游修正参数或解封后使用原 {@code bizId} 重试；
 *       若下游触发 {@link ErrorCode#DUPLICATE_BIZ_ID}（Redis 过期后由 MySQL {@code uk_biz_id} 兜底拦截），则保留防重键。</li>
 *   <li>Redis 异常时降级放行，由 MySQL 唯一索引 {@code uk_biz_id} 兜底，不阻断核心消息发送。</li>
 * </ul>
 */
@Slf4j
@Component
public class IdempotencyHandler extends SendHandler {

    public static final String IDEMPOTENCY_FLAG_VALUE = "1";

    private final StringRedisTemplate stringRedisTemplate;
    private final Duration ttl;

    public IdempotencyHandler(
            StringRedisTemplate stringRedisTemplate,
            @Value("${notify.idempotency.ttl-hours:24}") long ttlHours) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.ttl = Duration.ofHours(Math.max(1L, ttlHours));
    }

    @Override
    protected void doHandle(SendContext context) {
        String bizId = context.getBizId();
        String key = RedisKeys.idempotencyKey(bizId);

        boolean acquiredInRedis = false;
        try {
            Boolean acquired = stringRedisTemplate.opsForValue()
                    .setIfAbsent(key, IDEMPOTENCY_FLAG_VALUE, ttl);
            if (!Boolean.TRUE.equals(acquired)) {
                log.info("命中 Redis SETNX 防重拦截: bizId={}", bizId);
                throw new BizException(ErrorCode.DUPLICATE_BIZ_ID);
            }
            acquiredInRedis = true;
        } catch (BizException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.error("[ALERT] Redis SETNX 防重检查异常，降级由 MySQL 唯一索引兜底: bizId={}, error={}",
                    bizId, ex.getMessage());
        }

        try {
            proceed(context);
        } catch (RuntimeException ex) {
            if (acquiredInRedis && shouldReleaseOnException(ex)) {
                releaseQuietly(key, bizId);
            }
            throw ex;
        }
    }

    private boolean shouldReleaseOnException(RuntimeException ex) {
        // 下游命中 MySQL uk_biz_id 说明该 bizId 早已持久化，保留 Redis 键挡住后续重放
        if (ex instanceof BizException bizException) {
            return bizException.getCode() != ErrorCode.DUPLICATE_BIZ_ID.getCode();
        }
        return true;
    }

    private void releaseQuietly(String key, String bizId) {
        try {
            stringRedisTemplate.delete(key);
        } catch (RuntimeException ex) {
            log.warn("释放防重键失败（将由 TTL 自然过期）: bizId={}, error={}", bizId, ex.getMessage());
        }
    }
}
