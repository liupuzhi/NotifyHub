package com.notifyhub.core.mq;

import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.config.LogBusProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;

/**
 * V5 消费端基于 Redis {@code SETNX} 的外发幂等抢占锁（Key: {@code notify:dispatch:claim:{messageId}}）。
 *
 * <p>V5 取消主链路同步写库后，消费端拉到消息时 {@code msg_record} 可能尚未被攒批消费者落盘，
 * 因此将原数据库行锁抢占（{@code 10 → 15}）迁移至 Redis 原子 {@code SETNX}：
 * <ul>
 *   <li>外发前抢占成功者才有权调用外部供应商；重复投递直接跳过；</li>
 *   <li>确定未送达的可重试失败（{@code 5001/5002} 且非末次重试）释放锁以便重投；</li>
 *   <li>外发成功、读超时（{@code 5003}）与末次重试耗尽均保留锁，彻底杜绝重复发短信；</li>
 *   <li>后台自动补偿重投前显式释放锁，使低优/邮件补投能重新获得发送权。</li>
 * </ul>
 * </p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RedisDispatchClaimGuard {

    public static final String CLAIM_FLAG_VALUE = "1";

    private final StringRedisTemplate stringRedisTemplate;
    private final LogBusProperties logBusProperties;

    /**
     * 原子抢占消息外发权。
     *
     * <p>Redis 异常直接向上抛出，交由 RocketMQ 重投，绝不在无法校验幂等的情况下盲发或静默丢单。</p>
     */
    public boolean tryClaim(String messageId) {
        if (!StringUtils.hasText(messageId)) {
            return false;
        }
        String key = RedisKeys.dispatchClaimKey(messageId.trim());
        Boolean acquired = stringRedisTemplate.opsForValue()
                .setIfAbsent(key, CLAIM_FLAG_VALUE, resolveClaimTtl());
        return Boolean.TRUE.equals(acquired);
    }

    /**
     * 判断指定消息当前是否已持有外发抢占锁（供群发批消息重投撤回时识别已外发条目）。
     */
    public boolean isClaimed(String messageId) {
        if (!StringUtils.hasText(messageId)) {
            return false;
        }
        String key = RedisKeys.dispatchClaimKey(messageId.trim());
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(key));
    }

    /**
     * 释放外发抢占锁（用于可重试失败回退或后台补偿重投前清理）。
     */
    public void release(String messageId) {
        if (!StringUtils.hasText(messageId)) {
            return;
        }
        String key = RedisKeys.dispatchClaimKey(messageId.trim());
        try {
            stringRedisTemplate.delete(key);
        } catch (RuntimeException ex) {
            log.warn("释放消费端 Redis 抢占锁失败: messageId={}, error={}", messageId, ex.getMessage());
        }
    }

    private Duration resolveClaimTtl() {
        return Duration.ofHours(Math.max(1L, logBusProperties.getClaimLockTtlHours()));
    }
}
