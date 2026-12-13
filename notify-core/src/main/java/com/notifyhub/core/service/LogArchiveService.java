package com.notifyhub.core.service;

import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.LogBusProperties;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mq.LogArchiveBatchProcessor;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MsgLogEvent;
import com.notifyhub.core.mq.MsgLogEventPublisher;
import com.notifyhub.core.service.MsgLogEventAggregator.AggregatedBatch;
import com.notifyhub.core.service.MsgLogEventAggregator.MergedLogEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 消息流水异步攒批落库服务（实现 {@link LogArchiveBatchProcessor}）。
 *
 * <p>核心落库架构：</p>
 * <ol>
 *   <li><b>批次内合并（{@link MsgLogEventAggregator}）</b>：同一批次按 {@code message_id}（含同批
 *       {@code vendor_msg_id → message_id} 关联）先行聚合，保留最高合法状态与全部非空基础字段，
 *       {@code 30/40} 终态优先且互不覆盖；</li>
 *   <li><b>单事务真批处理（配合 {@code rewriteBatchedStatements=true}）</b>：
 *       初始新流水执行批量 {@code INSERT ... ON DUPLICATE KEY UPDATE}（按单向状态机与
 *       {@code message_id = VALUES(message_id)} 保护防回退与 {@code uk_biz_id} 误覆写），
 *       纯状态推进按目标状态执行 JDBC 批处理条件更新（{@code WHERE ... AND status NOT IN (30, 40) AND ...}）；</li>
 *   <li><b>跨批次乱序兜底</b>：仅对更新影响行数为 0 的推进事件执行一次批量存在性查询，
 *       若记录已处于终态或更高状态则静默丢弃（拦截迟到 {@code 20} 与重复/干扰回调），
 *       若初始流水尚未落库（如 {@code 30} 跨批次先于 {@code 10} 到达）则在数据库事务提交后
 *       阶梯延迟重投 {@code MSG_LOG_TOPIC} 等待 {@code 10} 落库闭环，超过上限则告警放弃防死循环。</li>
 * </ol>
 */
@Slf4j
@Service
public class LogArchiveService implements LogArchiveBatchProcessor {

    private static final int SELECT_IN_CHUNK_SIZE = 500;

    /**
     * 批量初始建单 UPSERT：
     * <ul>
     *   <li>{@code ON DUPLICATE KEY UPDATE} 中无 {@code ?} 占位符，便于 MySQL Connector/J
     *       {@code rewriteBatchedStatements=true} 将多行重写为单条多值 {@code INSERT}；</li>
     *   <li>严格校验 {@code message_id = VALUES(message_id)} 防止 {@code uk_biz_id} 冲突误改其它流水；</li>
     *   <li>MySQL {@code ON DUPLICATE KEY UPDATE} 从左至右求值，因此将 {@code status} 放在最后一个赋值位，
     *       确保前面所有列均基于旧 {@code status} 判断单向状态机条件。</li>
     * </ul>
     */
    static final String SQL_BATCH_UPSERT_CREATE = """
            INSERT INTO msg_record (
                message_id, biz_id, template_code, channel_type, priority,
                receiver, rendered_content, vendor_code, vendor_msg_id, status,
                fail_reason, error_code, expire_time, next_query_time, next_retry_time
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                vendor_code = IF(
                    message_id = VALUES(message_id)
                    AND status NOT IN (30, 40)
                    AND ((VALUES(status) IN (30, 40) AND (status < VALUES(status) OR status = 45))
                         OR (VALUES(status) IN (20, 45) AND status < 20)),
                    COALESCE(NULLIF(vendor_code, ''), VALUES(vendor_code)),
                    vendor_code
                ),
                vendor_msg_id = IF(
                    message_id = VALUES(message_id)
                    AND status NOT IN (30, 40)
                    AND ((VALUES(status) IN (30, 40) AND (status < VALUES(status) OR status = 45))
                         OR (VALUES(status) IN (20, 45) AND status < 20)),
                    COALESCE(NULLIF(vendor_msg_id, ''), VALUES(vendor_msg_id)),
                    vendor_msg_id
                ),
                fail_reason = IF(
                    message_id = VALUES(message_id)
                    AND status NOT IN (30, 40)
                    AND ((VALUES(status) IN (30, 40) AND (status < VALUES(status) OR status = 45))
                         OR (VALUES(status) IN (20, 45) AND status < 20)),
                    VALUES(fail_reason),
                    fail_reason
                ),
                error_code = IF(
                    message_id = VALUES(message_id)
                    AND status NOT IN (30, 40)
                    AND ((VALUES(status) IN (30, 40) AND (status < VALUES(status) OR status = 45))
                         OR (VALUES(status) IN (20, 45) AND status < 20)),
                    VALUES(error_code),
                    error_code
                ),
                query_count = IF(
                    message_id = VALUES(message_id)
                    AND status NOT IN (30, 40)
                    AND VALUES(status) = 45
                    AND status < 20,
                    0,
                    query_count
                ),
                next_query_time = IF(
                    message_id = VALUES(message_id)
                    AND status NOT IN (30, 40)
                    AND ((VALUES(status) IN (30, 40) AND (status < VALUES(status) OR status = 45))
                         OR (VALUES(status) IN (20, 45) AND status < 20)),
                    VALUES(next_query_time),
                    next_query_time
                ),
                next_retry_time = IF(
                    message_id = VALUES(message_id)
                    AND status NOT IN (30, 40)
                    AND ((VALUES(status) IN (30, 40) AND (status < VALUES(status) OR status = 45))
                         OR (VALUES(status) IN (20, 45) AND status < 20)),
                    VALUES(next_retry_time),
                    next_retry_time
                ),
                status = IF(
                    message_id = VALUES(message_id)
                    AND status NOT IN (30, 40)
                    AND ((VALUES(status) IN (30, 40) AND (status < VALUES(status) OR status = 45))
                         OR (VALUES(status) IN (20, 45) AND status < 20)),
                    VALUES(status),
                    status
                )
            """;

    private static final String SQL_UPDATE_VENDOR_ACCEPTED_BY_MESSAGE_ID =
            buildVendorAcceptedUpdateSql("message_id");
    private static final String SQL_UPDATE_VENDOR_ACCEPTED_BY_VENDOR_MSG_ID =
            buildVendorAcceptedUpdateSql("vendor_msg_id");

    private static final String SQL_UPDATE_DELIVERED_BY_MESSAGE_ID =
            buildDeliveredUpdateSql("message_id");
    private static final String SQL_UPDATE_DELIVERED_BY_VENDOR_MSG_ID =
            buildDeliveredUpdateSql("vendor_msg_id");

    private static final String SQL_UPDATE_FAILED_BY_MESSAGE_ID =
            buildFailedUpdateSql("message_id");
    private static final String SQL_UPDATE_FAILED_BY_VENDOR_MSG_ID =
            buildFailedUpdateSql("vendor_msg_id");

    private static final String SQL_UPDATE_UNKNOWN_BY_MESSAGE_ID =
            buildUnknownUpdateSql("message_id");
    private static final String SQL_UPDATE_UNKNOWN_BY_VENDOR_MSG_ID =
            buildUnknownUpdateSql("vendor_msg_id");

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final MsgLogEventPublisher msgLogEventPublisher;
    private final LogBusProperties logBusProperties;
    private final StatusReaperProperties statusProperties;

    private final AtomicLong batchesProcessed = new AtomicLong();
    private final AtomicLong eventsReceived = new AtomicLong();
    private final AtomicLong mergedEvents = new AtomicLong();
    private final AtomicLong createRowsExecuted = new AtomicLong();
    private final AtomicLong transitionUpdatesExecuted = new AtomicLong();
    private final AtomicLong transitionUpdatesApplied = new AtomicLong();
    private final AtomicLong staleTransitionsIgnored = new AtomicLong();
    private final AtomicLong outOfOrderRedelivered = new AtomicLong();
    private final AtomicLong outOfOrderDropped = new AtomicLong();
    private final AtomicLong invalidEventsSkipped = new AtomicLong();

    public LogArchiveService(JdbcTemplate jdbcTemplate,
                             TransactionTemplate transactionTemplate,
                             MsgLogEventPublisher msgLogEventPublisher,
                             LogBusProperties logBusProperties,
                             StatusReaperProperties statusProperties) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.transactionTemplate = Objects.requireNonNull(transactionTemplate, "transactionTemplate must not be null");
        this.msgLogEventPublisher = Objects.requireNonNull(msgLogEventPublisher, "msgLogEventPublisher must not be null");
        this.logBusProperties = Objects.requireNonNull(logBusProperties, "logBusProperties must not be null");
        this.statusProperties = Objects.requireNonNull(statusProperties, "statusProperties must not be null");
    }

    @Override
    public void archiveBatch(List<MsgLogEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }

        AggregatedBatch batch = MsgLogEventAggregator.aggregate(events);
        if (batch.skippedInvalidCount() > 0) {
            invalidEventsSkipped.addAndGet(batch.skippedInvalidCount());
        }
        if (batch.totalMergedCount() == 0) {
            batchesProcessed.incrementAndGet();
            eventsReceived.addAndGet(events.size());
            return;
        }

        DbBatchOutcome outcome = transactionTemplate.execute(status -> executeDatabasePhase(batch));
        if (outcome == null) {
            throw new IllegalStateException("流水攒批落库事务返回空结果");
        }

        // 网络延迟重投放在数据库事务提交之后，避免持有数据库连接执行 MQ RPC
        int redelivered = 0;
        int dropped = 0;
        for (MergedLogEvent pending : outcome.toRedeliver()) {
            if (redeliverOutOfOrder(pending)) {
                redelivered++;
            } else {
                dropped++;
            }
        }

        batchesProcessed.incrementAndGet();
        eventsReceived.addAndGet(events.size());
        mergedEvents.addAndGet(batch.totalMergedCount());
        createRowsExecuted.addAndGet(batch.createEvents().size());
        transitionUpdatesExecuted.addAndGet(outcome.transitionsExecuted());
        transitionUpdatesApplied.addAndGet(outcome.transitionsApplied());
        staleTransitionsIgnored.addAndGet(outcome.staleIgnored());
        outOfOrderRedelivered.addAndGet(redelivered);
        outOfOrderDropped.addAndGet(dropped);

        log.debug("流水攒批落库完成: rawEvents={}, merged={}, creates={}, transitionsApplied={}/{}, "
                        + "staleIgnored={}, redelivered={}, dropped={}",
                events.size(), batch.totalMergedCount(), batch.createEvents().size(),
                outcome.transitionsApplied(), outcome.transitionsExecuted(),
                outcome.staleIgnored(), redelivered, dropped);
    }

    /**
     * 获取落库服务的累计统计快照（供监控排查、单元测试与压测验收）。
     */
    public PersistStats snapshotStats() {
        return new PersistStats(
                batchesProcessed.get(),
                eventsReceived.get(),
                mergedEvents.get(),
                createRowsExecuted.get(),
                transitionUpdatesExecuted.get(),
                transitionUpdatesApplied.get(),
                staleTransitionsIgnored.get(),
                outOfOrderRedelivered.get(),
                outOfOrderDropped.get(),
                invalidEventsSkipped.get());
    }

    private DbBatchOutcome executeDatabasePhase(AggregatedBatch batch) {
        if (!batch.createEvents().isEmpty()) {
            batchUpsertCreates(batch.createEvents());
        }

        List<MergedLogEvent> missedByMessageId = new ArrayList<>();
        int appliedByMsgId = executeTransitionGroups(batch.messageIdTransitions(), false, missedByMessageId);

        List<MergedLogEvent> missedByVendorMsgId = new ArrayList<>();
        int appliedByVendorId = executeTransitionGroups(batch.vendorMsgIdTransitions(), true, missedByVendorMsgId);

        List<MergedLogEvent> toRedeliver = new ArrayList<>();
        int staleIgnored = 0;

        if (!missedByMessageId.isEmpty()) {
            Map<String, Integer> existingStatuses = queryStatusesByColumn(LookupColumn.MESSAGE_ID,
                    missedByMessageId.stream().map(MergedLogEvent::messageId).toList());
            for (MergedLogEvent missed : missedByMessageId) {
                Integer currentStatus = existingStatuses.get(missed.messageId());
                if (currentStatus != null && !MsgLogEventAggregator.canTransition(currentStatus, missed.status())) {
                    staleIgnored++;
                    log.debug("条件更新未命中且数据库已达终态或更高状态，丢弃乱序/重复推进事件: "
                                    + "messageId={}, dbStatus={}, targetStatus={}",
                            missed.messageId(), currentStatus, missed.status());
                } else {
                    toRedeliver.add(missed);
                }
            }
        }

        if (!missedByVendorMsgId.isEmpty()) {
            Map<String, Integer> existingStatuses = queryStatusesByColumn(LookupColumn.VENDOR_MSG_ID,
                    missedByVendorMsgId.stream().map(MergedLogEvent::vendorMsgId).toList());
            for (MergedLogEvent missed : missedByVendorMsgId) {
                Integer currentStatus = existingStatuses.get(missed.vendorMsgId());
                if (currentStatus != null && !MsgLogEventAggregator.canTransition(currentStatus, missed.status())) {
                    staleIgnored++;
                    log.debug("按 vendorMsgId 条件更新未命中且数据库已达终态或更高状态，丢弃乱序/重复回调: "
                                    + "vendorMsgId={}, dbStatus={}, targetStatus={}",
                            missed.vendorMsgId(), currentStatus, missed.status());
                } else {
                    toRedeliver.add(missed);
                }
            }
        }

        int totalTransitions = batch.messageIdTransitions().size() + batch.vendorMsgIdTransitions().size();
        return new DbBatchOutcome(totalTransitions, appliedByMsgId + appliedByVendorId, staleIgnored, toRedeliver);
    }

    int[] batchUpsertCreates(List<MergedLogEvent> createEvents) {
        LocalDateTime batchNow = LocalDateTime.now().withNano(0);
        long batchNowMillis = System.currentTimeMillis();
        return jdbcTemplate.batchUpdate(SQL_BATCH_UPSERT_CREATE, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                MergedLogEvent item = createEvents.get(i);
                ps.setString(1, item.messageId());
                ps.setString(2, item.bizId());
                ps.setString(3, item.templateCode());
                setNullableString(ps, 4, item.channelType());
                setNullableInt(ps, 5, item.priority());
                ps.setString(6, item.receiver());
                ps.setString(7, item.renderedContent());
                setNullableString(ps, 8, item.vendorCode());
                setNullableString(ps, 9, item.vendorMsgId());
                ps.setInt(10, item.status());
                setNullableString(ps, 11, item.failReason());
                setNullableInt(ps, 12, item.errorCode());
                setNullableTimestamp(ps, 13, MessageDispatchTask.toLocalDateTime(item.expireAtMillis()));
                setNullableTimestamp(ps, 14, computeInitialNextQueryTime(item, batchNow));
                setNullableTimestamp(ps, 15, computeInitialNextRetryTime(item, batchNow, batchNowMillis));
            }

            @Override
            public int getBatchSize() {
                return createEvents.size();
            }
        });
    }

    private int executeTransitionGroups(List<MergedLogEvent> transitions,
                                        boolean byVendorMsgId,
                                        List<MergedLogEvent> missedCollector) {
        if (transitions.isEmpty()) {
            return 0;
        }
        List<MergedLogEvent> vendorAcceptedGroup = new ArrayList<>();
        List<MergedLogEvent> deliveredGroup = new ArrayList<>();
        List<MergedLogEvent> failedGroup = new ArrayList<>();
        List<MergedLogEvent> unknownGroup = new ArrayList<>();

        for (MergedLogEvent item : transitions) {
            switch (item.status()) {
                case MsgStatus.VENDOR_ACCEPTED -> vendorAcceptedGroup.add(item);
                case MsgStatus.DELIVERED -> deliveredGroup.add(item);
                case MsgStatus.FAILED -> failedGroup.add(item);
                case MsgStatus.UNKNOWN -> unknownGroup.add(item);
                default -> log.warn("忽略不支持批量条件更新的推进状态: messageId={}, vendorMsgId={}, status={}",
                        item.messageId(), item.vendorMsgId(), item.status());
            }
        }

        int applied = 0;
        if (!vendorAcceptedGroup.isEmpty()) {
            applied += batchUpdateVendorAccepted(vendorAcceptedGroup, byVendorMsgId, missedCollector);
        }
        if (!deliveredGroup.isEmpty()) {
            applied += batchUpdateDelivered(deliveredGroup, byVendorMsgId, missedCollector);
        }
        if (!failedGroup.isEmpty()) {
            applied += batchUpdateFailed(failedGroup, byVendorMsgId, missedCollector);
        }
        if (!unknownGroup.isEmpty()) {
            applied += batchUpdateUnknown(unknownGroup, byVendorMsgId, missedCollector);
        }
        return applied;
    }

    private int batchUpdateVendorAccepted(List<MergedLogEvent> group,
                                          boolean byVendorMsgId,
                                          List<MergedLogEvent> missedCollector) {
        String sql = byVendorMsgId ? SQL_UPDATE_VENDOR_ACCEPTED_BY_VENDOR_MSG_ID : SQL_UPDATE_VENDOR_ACCEPTED_BY_MESSAGE_ID;
        int[] counts = jdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                MergedLogEvent item = group.get(i);
                setNullableString(ps, 1, item.vendorCode());
                setNullableString(ps, 2, item.vendorMsgId());
                ps.setInt(3, MsgStatus.VENDOR_ACCEPTED);
                ps.setString(4, byVendorMsgId ? item.vendorMsgId() : item.messageId());
                ps.setInt(5, MsgStatus.VENDOR_ACCEPTED);
            }

            @Override
            public int getBatchSize() {
                return group.size();
            }
        });
        return collectUpdateResults(group, counts, missedCollector);
    }

    private int batchUpdateDelivered(List<MergedLogEvent> group,
                                     boolean byVendorMsgId,
                                     List<MergedLogEvent> missedCollector) {
        String sql = byVendorMsgId ? SQL_UPDATE_DELIVERED_BY_VENDOR_MSG_ID : SQL_UPDATE_DELIVERED_BY_MESSAGE_ID;
        int[] counts = jdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                MergedLogEvent item = group.get(i);
                setNullableString(ps, 1, item.vendorCode());
                setNullableString(ps, 2, item.vendorMsgId());
                ps.setInt(3, MsgStatus.DELIVERED);
                ps.setString(4, byVendorMsgId ? item.vendorMsgId() : item.messageId());
                ps.setInt(5, MsgStatus.DELIVERED);
            }

            @Override
            public int getBatchSize() {
                return group.size();
            }
        });
        return collectUpdateResults(group, counts, missedCollector);
    }

    private int batchUpdateFailed(List<MergedLogEvent> group,
                                  boolean byVendorMsgId,
                                  List<MergedLogEvent> missedCollector) {
        String sql = byVendorMsgId ? SQL_UPDATE_FAILED_BY_VENDOR_MSG_ID : SQL_UPDATE_FAILED_BY_MESSAGE_ID;
        int maxAutoRequeue = statusProperties.getMaxAutoRequeueCount();
        long delay1 = statusProperties.resolveAutoRetryBackoffSeconds(0);
        long delay2 = statusProperties.resolveAutoRetryBackoffSeconds(1);
        long delay3 = statusProperties.resolveAutoRetryBackoffSeconds(2);

        int[] counts = jdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                MergedLogEvent item = group.get(i);
                setNullableString(ps, 1, item.vendorCode());
                setNullableString(ps, 2, item.vendorMsgId());
                setNullableString(ps, 3, item.failReason());
                setNullableInt(ps, 4, item.errorCode());
                ps.setInt(5, Boolean.TRUE.equals(item.scheduleAutoRetry()) ? 1 : 0);
                ps.setInt(6, maxAutoRequeue);
                ps.setLong(7, delay1);
                ps.setLong(8, delay2);
                ps.setLong(9, delay3);
                ps.setInt(10, MsgStatus.FAILED);
                ps.setString(11, byVendorMsgId ? item.vendorMsgId() : item.messageId());
                ps.setInt(12, MsgStatus.FAILED);
            }

            @Override
            public int getBatchSize() {
                return group.size();
            }
        });
        return collectUpdateResults(group, counts, missedCollector);
    }

    private int batchUpdateUnknown(List<MergedLogEvent> group,
                                   boolean byVendorMsgId,
                                   List<MergedLogEvent> missedCollector) {
        String sql = byVendorMsgId ? SQL_UPDATE_UNKNOWN_BY_VENDOR_MSG_ID : SQL_UPDATE_UNKNOWN_BY_MESSAGE_ID;
        long defaultInitialDelay = Math.max(0L, statusProperties.getUnknownInitialQueryDelaySeconds());
        int[] counts = jdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                MergedLogEvent item = group.get(i);
                long delaySeconds = item.initialQueryDelaySeconds() != null
                        ? Math.max(0L, item.initialQueryDelaySeconds())
                        : defaultInitialDelay;
                setNullableString(ps, 1, item.vendorCode());
                setNullableString(ps, 2, item.failReason());
                setNullableInt(ps, 3, item.errorCode());
                ps.setLong(4, delaySeconds);
                ps.setInt(5, MsgStatus.UNKNOWN);
                ps.setString(6, byVendorMsgId ? item.vendorMsgId() : item.messageId());
            }

            @Override
            public int getBatchSize() {
                return group.size();
            }
        });
        return collectUpdateResults(group, counts, missedCollector);
    }

    private int collectUpdateResults(List<MergedLogEvent> group,
                                     int[] counts,
                                     List<MergedLogEvent> missedCollector) {
        int applied = 0;
        for (int i = 0; i < group.size(); i++) {
            int affected = i < counts.length ? counts[i] : 0;
            if (affected == 0) {
                missedCollector.add(group.get(i));
            } else if (affected > 0 || affected == Statement.SUCCESS_NO_INFO) {
                applied++;
            } else {
                MergedLogEvent failed = group.get(i);
                throw new IllegalStateException(
                        "JDBC 批处理条件更新执行异常: affected=" + affected
                                + ", messageId=" + failed.messageId()
                                + ", vendorMsgId=" + failed.vendorMsgId()
                                + ", targetStatus=" + failed.status());
            }
        }
        return applied;
    }

    private Map<String, Integer> queryStatusesByColumn(LookupColumn lookupColumn, List<String> keys) {
        if (keys.isEmpty()) {
            return Map.of();
        }
        String columnName = lookupColumn.columnName;
        Map<String, Integer> result = new HashMap<>(keys.size());
        for (int start = 0; start < keys.size(); start += SELECT_IN_CHUNK_SIZE) {
            int end = Math.min(keys.size(), start + SELECT_IN_CHUNK_SIZE);
            List<String> chunk = keys.subList(start, end);
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            String sql = "SELECT " + columnName + ", status FROM msg_record WHERE " + columnName + " IN (" + placeholders + ")";
            jdbcTemplate.query(sql, ps -> {
                for (int i = 0; i < chunk.size(); i++) {
                    ps.setString(i + 1, chunk.get(i));
                }
            }, rs -> {
                String key = rs.getString(1);
                int status = rs.getInt(2);
                if (key != null) {
                    result.merge(key, status, LogArchiveService::preferMoreFinalStatus);
                }
            });
        }
        return result;
    }

    private enum LookupColumn {
        MESSAGE_ID("message_id"),
        VENDOR_MSG_ID("vendor_msg_id");

        private final String columnName;

        LookupColumn(String columnName) {
            this.columnName = columnName;
        }
    }

    private static int preferMoreFinalStatus(int a, int b) {
        if (MsgLogEventAggregator.isTerminal(a)) {
            return a;
        }
        if (MsgLogEventAggregator.isTerminal(b)) {
            return b;
        }
        return Math.max(a, b);
    }

    private boolean redeliverOutOfOrder(MergedLogEvent event) {
        int currentCount = event.redeliveryCount();
        int maxRedeliveries = Math.max(0, logBusProperties.getArchiveMaxOutOfOrderRedeliveries());
        if (currentCount >= maxRedeliveries) {
            log.error("[ALERT] 跨批次乱序状态推进事件达到最大延迟重投上限仍未命中初始流水，已放弃: "
                            + "messageId={}, vendorMsgId={}, targetStatus={}, redeliveryCount={}/{}",
                    event.messageId(), event.vendorMsgId(), event.status(), currentCount, maxRedeliveries);
            return false;
        }

        int nextCount = currentCount + 1;
        int delayLevel = logBusProperties.resolveOutOfOrderDelayLevel(currentCount);
        MsgLogEvent delayedEvent = event.toRedeliveryEvent(nextCount);
        msgLogEventPublisher.publishDelayed(delayedEvent, delayLevel);
        log.info("检测到跨批次乱序推进事件（初始流水尚未落库），已延迟重投 MSG_LOG_TOPIC: "
                        + "messageId={}, vendorMsgId={}, targetStatus={}, attempt={}/{}, delayLevel={}",
                event.messageId(), event.vendorMsgId(), event.status(), nextCount, maxRedeliveries, delayLevel);
        return true;
    }

    private LocalDateTime computeInitialNextQueryTime(MergedLogEvent item, LocalDateTime batchNow) {
        if (item.status() != MsgStatus.UNKNOWN) {
            return null;
        }
        long delaySeconds = item.initialQueryDelaySeconds() != null
                ? Math.max(0L, item.initialQueryDelaySeconds())
                : Math.max(0L, statusProperties.getUnknownInitialQueryDelaySeconds());
        return batchNow.plusSeconds(delaySeconds);
    }

    private LocalDateTime computeInitialNextRetryTime(MergedLogEvent item,
                                                      LocalDateTime batchNow,
                                                      long batchNowMillis) {
        if (item.status() != MsgStatus.FAILED || !Boolean.TRUE.equals(item.scheduleAutoRetry())) {
            return null;
        }
        if (statusProperties.getMaxAutoRequeueCount() <= 0) {
            return null;
        }
        if (item.expireAtMillis() != null && item.expireAtMillis() <= batchNowMillis) {
            return null;
        }
        return batchNow.plusSeconds(statusProperties.resolveAutoRetryBackoffSeconds(0));
    }

    private static String buildVendorAcceptedUpdateSql(String keyColumn) {
        return "UPDATE msg_record "
                + "SET vendor_code = COALESCE(NULLIF(vendor_code, ''), ?), "
                + "    vendor_msg_id = COALESCE(NULLIF(vendor_msg_id, ''), ?), "
                + "    status = ? "
                + "WHERE " + keyColumn + " = ? "
                + "  AND status NOT IN (30, 40) "
                + "  AND status < ?";
    }

    private static String buildDeliveredUpdateSql(String keyColumn) {
        return "UPDATE msg_record "
                + "SET vendor_code = COALESCE(NULLIF(vendor_code, ''), ?), "
                + "    vendor_msg_id = COALESCE(NULLIF(vendor_msg_id, ''), ?), "
                + "    fail_reason = NULL, "
                + "    error_code = NULL, "
                + "    next_query_time = NULL, "
                + "    next_retry_time = NULL, "
                + "    status = ? "
                + "WHERE " + keyColumn + " = ? "
                + "  AND status NOT IN (30, 40) "
                + "  AND (status < ? OR status = 45)";
    }

    private static String buildFailedUpdateSql(String keyColumn) {
        return "UPDATE msg_record "
                + "SET vendor_code = COALESCE(NULLIF(vendor_code, ''), ?), "
                + "    vendor_msg_id = COALESCE(NULLIF(vendor_msg_id, ''), ?), "
                + "    fail_reason = ?, "
                + "    error_code = ?, "
                + "    next_query_time = NULL, "
                + "    next_retry_time = CASE "
                + "        WHEN ? = 1 "
                + "             AND requeue_count < ? "
                + "             AND (expire_time IS NULL OR expire_time > NOW()) "
                + "        THEN DATE_ADD(NOW(), INTERVAL ("
                + "            CASE requeue_count "
                + "                WHEN 0 THEN ? "
                + "                WHEN 1 THEN ? "
                + "                ELSE ? "
                + "            END"
                + "        ) SECOND) "
                + "        ELSE NULL "
                + "    END, "
                + "    status = ? "
                + "WHERE " + keyColumn + " = ? "
                + "  AND status NOT IN (30, 40) "
                + "  AND (status < ? OR status = 45)";
    }

    private static String buildUnknownUpdateSql(String keyColumn) {
        return "UPDATE msg_record "
                + "SET vendor_code = COALESCE(NULLIF(vendor_code, ''), ?), "
                + "    fail_reason = ?, "
                + "    error_code = ?, "
                + "    query_count = 0, "
                + "    next_query_time = DATE_ADD(NOW(), INTERVAL ? SECOND), "
                + "    next_retry_time = NULL, "
                + "    status = ? "
                + "WHERE " + keyColumn + " = ? "
                + "  AND status NOT IN (30, 40) "
                + "  AND status < 20";
    }

    private static void setNullableString(PreparedStatement ps, int index, String value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value);
        }
    }

    private static void setNullableInt(PreparedStatement ps, int index, Integer value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.INTEGER);
        } else {
            ps.setInt(index, value);
        }
    }

    private static void setNullableTimestamp(PreparedStatement ps, int index, LocalDateTime value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.TIMESTAMP);
        } else {
            ps.setTimestamp(index, Timestamp.valueOf(value));
        }
    }

    private record DbBatchOutcome(int transitionsExecuted,
                                  int transitionsApplied,
                                  int staleIgnored,
                                  List<MergedLogEvent> toRedeliver) {
    }

    /**
     * 流水攒批落库累计统计快照。
     */
    public record PersistStats(long batchesProcessed,
                               long eventsReceived,
                               long mergedEvents,
                               long createRowsExecuted,
                               long transitionUpdatesExecuted,
                               long transitionUpdatesApplied,
                               long staleTransitionsIgnored,
                               long outOfOrderRedelivered,
                               long outOfOrderDropped,
                               long invalidEventsSkipped) {
    }
}
