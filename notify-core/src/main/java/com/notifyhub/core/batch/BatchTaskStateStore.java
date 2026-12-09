package com.notifyhub.core.batch;

import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.config.BatchTaskProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 群发任务状态与统计进度 Redis 存储（Hash Key: {@code notify:task:status:{taskId}}）。
 */
@Component
@RequiredArgsConstructor
public class BatchTaskStateStore {

    public static final String FIELD_STATUS = "status";
    public static final String FIELD_TEMPLATE_CODE = "templateCode";
    public static final String FIELD_TOTAL_LINES = "totalLines";
    public static final String FIELD_VALID_COUNT = "validCount";
    public static final String FIELD_INVALID_COUNT = "invalidCount";
    public static final String FIELD_BLACKLISTED_COUNT = "blacklistedCount";
    public static final String FIELD_DISPATCHED_BATCHES = "dispatchedBatches";
    public static final String FIELD_DISPATCHED_ITEMS = "dispatchedItems";
    public static final String FIELD_FAIL_REASON = "failReason";
    public static final String FIELD_CREATE_TIME = "createTime";
    public static final String FIELD_UPDATE_TIME = "updateTime";

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final StringRedisTemplate stringRedisTemplate;
    private final BatchTaskProperties properties;

    /**
     * 初始化群发任务状态为 {@link BatchTaskStatus#RUNNING} 并设置过期时间。
     */
    public void initRunning(String taskId, String templateCode) {
        String key = RedisKeys.taskStatusKey(taskId);
        String now = nowString();
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put(FIELD_STATUS, BatchTaskStatus.RUNNING.name());
        fields.put(FIELD_TEMPLATE_CODE, templateCode);
        fields.put(FIELD_TOTAL_LINES, "0");
        fields.put(FIELD_VALID_COUNT, "0");
        fields.put(FIELD_INVALID_COUNT, "0");
        fields.put(FIELD_BLACKLISTED_COUNT, "0");
        fields.put(FIELD_DISPATCHED_BATCHES, "0");
        fields.put(FIELD_DISPATCHED_ITEMS, "0");
        fields.put(FIELD_CREATE_TIME, now);
        fields.put(FIELD_UPDATE_TIME, now);
        stringRedisTemplate.opsForHash().putAll(key, fields);
        stringRedisTemplate.expire(key, ttl());
    }

    /**
     * 刷新进行中的统计计数（每投递一个分片调用一次，避免逐行写 Redis）。
     */
    public void updateProgress(String taskId, BatchTaskStats stats) {
        String key = RedisKeys.taskStatusKey(taskId);
        Map<String, String> fields = statsFields(stats);
        fields.put(FIELD_UPDATE_TIME, nowString());
        stringRedisTemplate.opsForHash().putAll(key, fields);
    }

    /**
     * 标记任务流式投递完成。
     */
    public void markCompleted(String taskId, BatchTaskStats stats) {
        writeTerminalState(taskId, BatchTaskStatus.COMPLETED, stats, null);
    }

    /**
     * 标记任务因撤回而中止。
     */
    public void markCancelled(String taskId, BatchTaskStats stats) {
        writeTerminalState(taskId, BatchTaskStatus.CANCELLED, stats, null);
    }

    /**
     * 判断任务状态键是否存在于 Redis。
     */
    public boolean exists(String taskId) {
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(RedisKeys.taskStatusKey(taskId)));
    }

    /**
     * 仅将已有任务的状态字段置为 {@link BatchTaskStatus#CANCELLED}（保留原有统计计数），
     * 供撤回接口在生产者已完成投递或位于其他节点时同步更新任务状态。
     */
    public void markCancelledStatus(String taskId) {
        String key = RedisKeys.taskStatusKey(taskId);
        if (!Boolean.TRUE.equals(stringRedisTemplate.hasKey(key))) {
            return;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put(FIELD_STATUS, BatchTaskStatus.CANCELLED.name());
        fields.put(FIELD_UPDATE_TIME, nowString());
        stringRedisTemplate.opsForHash().putAll(key, fields);
        stringRedisTemplate.expire(key, ttl());
    }

    /**
     * 标记任务执行失败。
     */
    public void markFailed(String taskId, BatchTaskStats stats, String failReason) {
        writeTerminalState(taskId, BatchTaskStatus.FAILED, stats,
                FailReasonHelper.normalize(failReason, "群发任务处理失败"));
    }

    /**
     * 查询任务的全部状态字段。
     */
    public Map<String, String> getState(String taskId) {
        Map<Object, Object> raw = stringRedisTemplate.opsForHash().entries(RedisKeys.taskStatusKey(taskId));
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> result = new LinkedHashMap<>(raw.size());
        for (Map.Entry<Object, Object> entry : raw.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                result.put(entry.getKey().toString(), entry.getValue().toString());
            }
        }
        return result;
    }

    private void writeTerminalState(String taskId, BatchTaskStatus status,
                                    BatchTaskStats stats, String failReason) {
        String key = RedisKeys.taskStatusKey(taskId);
        Map<String, String> fields = statsFields(stats);
        fields.put(FIELD_STATUS, status.name());
        fields.put(FIELD_UPDATE_TIME, nowString());
        if (failReason != null) {
            fields.put(FIELD_FAIL_REASON, failReason);
        }
        stringRedisTemplate.opsForHash().putAll(key, fields);
        stringRedisTemplate.expire(key, ttl());
    }

    private Map<String, String> statsFields(BatchTaskStats stats) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put(FIELD_TOTAL_LINES, String.valueOf(stats.getTotalLines()));
        fields.put(FIELD_VALID_COUNT, String.valueOf(stats.getValidCount()));
        fields.put(FIELD_INVALID_COUNT, String.valueOf(stats.getInvalidCount()));
        fields.put(FIELD_BLACKLISTED_COUNT, String.valueOf(stats.getBlacklistedCount()));
        fields.put(FIELD_DISPATCHED_BATCHES, String.valueOf(stats.getDispatchedBatches()));
        fields.put(FIELD_DISPATCHED_ITEMS, String.valueOf(stats.getDispatchedItems()));
        return fields;
    }

    private Duration ttl() {
        return Duration.ofSeconds(properties.getTaskTtlSeconds());
    }

    private String nowString() {
        return LocalDateTime.now().format(TIME_FORMATTER);
    }
}
