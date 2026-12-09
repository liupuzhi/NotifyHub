package com.notifyhub.core.batch;

import com.notifyhub.core.common.RedisKeys;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 群发任务撤回标记查询器。
 *
 * <p>查询 Redis 撤回键 {@code notify:task:cancel:{taskId}}；
 * 后续实现撤回接口时可在本类前置叠加 Caffeine 本地缓存与广播刷新，
 * 生产端与消费端调用点保持不变。</p>
 */
@Component
@RequiredArgsConstructor
public class TaskCancelChecker {

    private final StringRedisTemplate stringRedisTemplate;

    /**
     * 判断指定群发任务是否已被撤回。
     */
    public boolean isCancelled(String taskId) {
        if (!StringUtils.hasText(taskId)) {
            return false;
        }
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(RedisKeys.taskCancelKey(taskId)));
    }
}
