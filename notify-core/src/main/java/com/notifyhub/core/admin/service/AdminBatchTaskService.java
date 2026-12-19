package com.notifyhub.core.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.admin.dto.AdminBatchTaskResp;
import com.notifyhub.core.admin.dto.PageResp;
import com.notifyhub.core.admin.dto.TaskConvergenceRow;
import com.notifyhub.core.batch.BatchTaskStateStore;
import com.notifyhub.core.batch.BatchTaskStatus;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.mapper.MsgBatchTaskMapper;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgBatchTask;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * 群发任务管理端双源查询服务：
 * 阶段一融合 Redis 实时进度与 MySQL msg_batch_task；阶段二通过 uk_biz_id 前缀范围聚合 msg_record 收敛结果。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminBatchTaskService {

    private final MsgBatchTaskMapper msgBatchTaskMapper;
    private final MsgRecordMapper msgRecordMapper;
    private final BatchTaskStateStore batchTaskStateStore;

    public PageResp<AdminBatchTaskResp> listTasks(String status, String templateCode, String keyword, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));

        LambdaQueryWrapper<MsgBatchTask> query = Wrappers.lambdaQuery();
        if (StringUtils.hasText(status)) {
            query.eq(MsgBatchTask::getStatus, status.trim().toUpperCase());
        }
        if (StringUtils.hasText(templateCode)) {
            query.eq(MsgBatchTask::getTemplateCode, templateCode.trim());
        }
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            query.and(w -> w.like(MsgBatchTask::getTaskId, kw)
                    .or().like(MsgBatchTask::getTemplateCode, kw)
                    .or().like(MsgBatchTask::getFileName, kw));
        }
        long total = msgBatchTaskMapper.selectCount(query);
        long offset = (long) (safePage - 1) * safeSize;
        List<MsgBatchTask> rows = total == 0 || offset >= total
                ? List.of()
                : msgBatchTaskMapper.selectList(query
                        .orderByDesc(MsgBatchTask::getCreateTime)
                        .orderByDesc(MsgBatchTask::getId)
                        .last("LIMIT " + offset + ", " + safeSize));
        LocalDateTime now = LocalDateTime.now();
        List<AdminBatchTaskResp> items = rows.stream()
                .map(task -> enrichTask(task, now))
                .toList();
        return PageResp.of(items, total, safePage, safeSize);
    }

    public AdminBatchTaskResp getTaskDetail(String taskId) {
        String normalized = StringUtils.hasText(taskId) ? taskId.trim() : null;
        if (normalized == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "taskId不能为空");
        }
        MsgBatchTask dbTask = msgBatchTaskMapper.selectByTaskId(normalized);
        Map<String, String> redisState = safeReadRedisState(normalized);
        if (dbTask == null && (redisState == null || redisState.isEmpty())) {
            throw new BizException(ErrorCode.TASK_NOT_FOUND);
        }
        return buildTaskResp(normalized, dbTask, redisState, LocalDateTime.now());
    }

    public List<AdminBatchTaskResp> listActiveTasks(int limit) {
        int safeLimit = Math.min(20, Math.max(1, limit));
        LocalDateTime cutoff = LocalDateTime.now().minusHours(24);
        List<MsgBatchTask> recent = msgBatchTaskMapper.selectList(
                Wrappers.<MsgBatchTask>lambdaQuery()
                        .and(w -> w.eq(MsgBatchTask::getStatus, BatchTaskStatus.RUNNING.name())
                                .or().ge(MsgBatchTask::getCreateTime, cutoff))
                        .orderByDesc(MsgBatchTask::getCreateTime)
                        .last("LIMIT " + safeLimit));
        LocalDateTime now = LocalDateTime.now();
        return recent.stream()
                .map(task -> enrichTask(task, now))
                .toList();
    }

    private AdminBatchTaskResp enrichTask(MsgBatchTask dbTask, LocalDateTime now) {
        Map<String, String> redisState = safeReadRedisState(dbTask.getTaskId());
        return buildTaskResp(dbTask.getTaskId(), dbTask, redisState, now);
    }

    private AdminBatchTaskResp buildTaskResp(String taskId,
                                             MsgBatchTask dbTask,
                                             Map<String, String> redisState,
                                             LocalDateTime now) {
        String templateCode = dbTask != null ? dbTask.getTemplateCode() : null;
        String fileName = dbTask != null ? dbTask.getFileName() : null;
        String status = dbTask != null ? dbTask.getStatus() : BatchTaskStatus.RUNNING.name();
        long totalLines = dbTask != null && dbTask.getTotalLines() != null ? dbTask.getTotalLines() : 0L;
        long validCount = dbTask != null && dbTask.getValidCount() != null ? dbTask.getValidCount() : 0L;
        long invalidCount = dbTask != null && dbTask.getInvalidCount() != null ? dbTask.getInvalidCount() : 0L;
        long blacklistedCount = dbTask != null && dbTask.getBlacklistedCount() != null ? dbTask.getBlacklistedCount() : 0L;
        int dispatchedBatches = dbTask != null && dbTask.getDispatchedBatches() != null ? dbTask.getDispatchedBatches() : 0;
        long dispatchedItems = dbTask != null && dbTask.getDispatchedItems() != null ? dbTask.getDispatchedItems() : 0L;
        String failReason = dbTask != null ? dbTask.getFailReason() : null;
        LocalDateTime cancelledAt = dbTask != null ? dbTask.getCancelledAt() : null;
        LocalDateTime createTime = dbTask != null ? dbTask.getCreateTime() : null;
        LocalDateTime updateTime = dbTask != null ? dbTask.getUpdateTime() : null;

        boolean mergeRedis = redisState != null && !redisState.isEmpty()
                && (dbTask == null || BatchTaskStatus.RUNNING.name().equals(status));
        if (mergeRedis) {
            if (!StringUtils.hasText(templateCode)) {
                templateCode = redisState.get(BatchTaskStateStore.FIELD_TEMPLATE_CODE);
            }
            String redisStatus = redisState.get(BatchTaskStateStore.FIELD_STATUS);
            if (StringUtils.hasText(redisStatus)) {
                status = redisStatus;
            }
            totalLines = Math.max(totalLines, parseLong(redisState.get(BatchTaskStateStore.FIELD_TOTAL_LINES)));
            validCount = Math.max(validCount, parseLong(redisState.get(BatchTaskStateStore.FIELD_VALID_COUNT)));
            invalidCount = Math.max(invalidCount, parseLong(redisState.get(BatchTaskStateStore.FIELD_INVALID_COUNT)));
            blacklistedCount = Math.max(blacklistedCount, parseLong(redisState.get(BatchTaskStateStore.FIELD_BLACKLISTED_COUNT)));
            dispatchedBatches = Math.max(dispatchedBatches, (int) parseLong(redisState.get(BatchTaskStateStore.FIELD_DISPATCHED_BATCHES)));
            dispatchedItems = Math.max(dispatchedItems, parseLong(redisState.get(BatchTaskStateStore.FIELD_DISPATCHED_ITEMS)));
            if (!StringUtils.hasText(failReason)) {
                String rf = redisState.get(BatchTaskStateStore.FIELD_FAIL_REASON);
                failReason = StringUtils.hasText(rf) ? rf : null;
            }
            if (createTime == null) {
                createTime = parseDateTime(redisState.get(BatchTaskStateStore.FIELD_CREATE_TIME));
            }
            LocalDateTime redisUpdate = parseDateTime(redisState.get(BatchTaskStateStore.FIELD_UPDATE_TIME));
            if (redisUpdate != null && (updateTime == null || redisUpdate.isAfter(updateTime))) {
                updateTime = redisUpdate;
            }
        }

        TaskConvergenceRow conv = msgRecordMapper.selectTaskConvergenceStats(escapeLikePrefix(taskId + "_"));
        long totalTracked = conv != null ? conv.getTotalTracked() : 0L;
        long deliveredCount = conv != null ? conv.getDeliveredCount() : 0L;
        long cancelledFailedCount = conv != null ? conv.getCancelledFailedCount() : 0L;
        long otherFailedCount = conv != null ? conv.getOtherFailedCount() : 0L;
        long recordInFlight = conv != null ? conv.getInFlightCount() : 0L;
        long unknownCount = conv != null ? conv.getUnknownCount() : 0L;

        // 尚未被消费者落库但已投递进 MQ 的差额也属于在途消息
        long queuedUnrecorded = Math.max(0L, dispatchedItems - totalTracked);
        long effectiveInFlight = recordInFlight + queuedUnrecorded;

        boolean within24h = createTime == null || !createTime.isBefore(now.minusHours(24));
        boolean canCancel = BatchTaskStatus.RUNNING.name().equals(status)
                || (within24h && effectiveInFlight > 0);

        return AdminBatchTaskResp.builder()
                .taskId(taskId)
                .templateCode(templateCode)
                .fileName(fileName)
                .status(status)
                .totalLines(totalLines)
                .validCount(validCount)
                .invalidCount(invalidCount)
                .blacklistedCount(blacklistedCount)
                .dispatchedBatches(dispatchedBatches)
                .dispatchedItems(dispatchedItems)
                .failReason(failReason)
                .cancelledAt(cancelledAt)
                .createTime(createTime)
                .updateTime(updateTime)
                .totalTracked(totalTracked)
                .deliveredCount(deliveredCount)
                .cancelledFailedCount(cancelledFailedCount)
                .otherFailedCount(otherFailedCount)
                .inFlightCount(effectiveInFlight)
                .unknownCount(unknownCount)
                .canCancel(canCancel)
                .build();
    }

    private Map<String, String> safeReadRedisState(String taskId) {
        try {
            return batchTaskStateStore.getState(taskId);
        } catch (RuntimeException ex) {
            log.debug("读取 Redis 群发进度失败，回退 DB 数据: taskId={}, error={}", taskId, ex.getMessage());
            return Map.of();
        }
    }

    private long parseLong(String value) {
        if (!StringUtils.hasText(value)) {
            return 0L;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private LocalDateTime parseDateTime(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return LocalDateTime.parse(value.trim(), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (Exception ex) {
            return null;
        }
    }

    public static String escapeLikePrefix(String prefix) {
        return prefix
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }
}
