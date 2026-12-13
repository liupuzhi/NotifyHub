package com.notifyhub.core.service;

import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mq.MsgLogEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 流水日志批次内聚合器与单向状态机规则引擎（纯内存无 IO）。
 *
 * <p>核心职责：</p>
 * <ul>
 *   <li>同一批次内按 {@code message_id}（含同批 {@code vendor_msg_id → message_id} 自动反查关联）
 *       聚合多个状态事件，保留最高合法状态及全部非空基础字段；</li>
 *   <li>严格执行单向状态机：{@code 30 已送达} 与 {@code 40 终态失败} 均为不可逆终态且互不覆盖，
 *       先到达的终态胜出；{@code 45 结果未知} 属非终态，允许继续推进到 {@code 30/40}；</li>
 *   <li>隔离缺参或非法状态的脏事件，避免单条坏数据污染整批 JDBC 刷盘。</li>
 * </ul>
 */
@Slf4j
final class MsgLogEventAggregator {

    private static final String DEFAULT_FAILED_REASON = "外部通道发送失败";
    private static final String DEFAULT_UNKNOWN_REASON = "外部通道响应超时，结果未知";

    private MsgLogEventAggregator() {
    }

    /**
     * 校验是否为本中台定义的合法消息状态码。
     */
    static boolean isSupportedStatus(Integer status) {
        if (status == null) {
            return false;
        }
        return status == MsgStatus.ACCEPTED
                || status == MsgStatus.SENDING
                || status == MsgStatus.VENDOR_ACCEPTED
                || status == MsgStatus.DELIVERED
                || status == MsgStatus.FAILED
                || status == MsgStatus.UNKNOWN;
    }

    /**
     * 判断是否为不可逆终态（{@code 30 已送达} 或 {@code 40 终态失败}）。
     */
    static boolean isTerminal(int status) {
        return status == MsgStatus.DELIVERED || status == MsgStatus.FAILED;
    }

    /**
     * 单向状态机合法推进判定（与落库 SQL 条件严格一致）：
     * <ul>
     *   <li>终态 {@code 30/40} 绝不再发生任何状态变更（两终态互不覆盖）；</li>
     *   <li>推进至终态 {@code 30/40} 允许来自任意非终态（{@code 10/15/20/45}）；</li>
     *   <li>推进至中间态 {@code 20} 或 {@code 45} 仅允许来自 {@code 10/15}（{@code status < 20}），
     *       防止迟到或干扰事件覆写已受理 {@code 20} 或已进入对账的 {@code 45}。</li>
     * </ul>
     */
    static boolean canTransition(int currentStatus, int targetStatus) {
        if (isTerminal(currentStatus)) {
            return false;
        }
        if (targetStatus == MsgStatus.DELIVERED || targetStatus == MsgStatus.FAILED) {
            return currentStatus < targetStatus || currentStatus == MsgStatus.UNKNOWN;
        }
        if (targetStatus == MsgStatus.VENDOR_ACCEPTED || targetStatus == MsgStatus.UNKNOWN) {
            return currentStatus < MsgStatus.VENDOR_ACCEPTED;
        }
        return false;
    }

    /**
     * 判断两个状态是否为互斥终态冲突（{@code 30} 与 {@code 40} 互撞）。
     */
    static boolean isConflictingTerminal(int currentStatus, int incomingStatus) {
        return isTerminal(currentStatus) && isTerminal(incomingStatus) && currentStatus != incomingStatus;
    }

    /**
     * 对单个刷盘批次内的所有事件执行去重聚合，并拆分为批量 UPSERT 与批量条件 UPDATE 列表。
     */
    static AggregatedBatch aggregate(List<MsgLogEvent> events) {
        if (events == null || events.isEmpty()) {
            return AggregatedBatch.EMPTY;
        }

        // Pass 1：建立同批 vendorMsgId -> messageId 映射，使仅传 vendorMsgId 的回调可与同批 20/10 合并
        Map<String, String> vendorMsgIdToMessageId = new HashMap<>();
        for (MsgLogEvent event : events) {
            if (event == null) {
                continue;
            }
            String messageId = trimToNull(event.getMessageId());
            String vendorMsgId = trimToNull(event.getVendorMsgId());
            if (messageId != null && vendorMsgId != null) {
                vendorMsgIdToMessageId.putIfAbsent(vendorMsgId, messageId);
            }
        }

        // Pass 2：按 messageId（或独立 vendorMsgId）顺序合并，保留最高合法状态及全部非空基础字段
        Map<String, MutableMergedEvent> byMessageId = new LinkedHashMap<>();
        Map<String, MutableMergedEvent> byVendorMsgIdOnly = new LinkedHashMap<>();
        int skippedInvalidCount = 0;

        for (MsgLogEvent event : events) {
            if (event == null || !isSupportedStatus(event.getStatus())) {
                skippedInvalidCount++;
                log.error("[ALERT] 落库聚合跳过空事件或非法状态事件: event={}", event);
                continue;
            }

            String messageId = trimToNull(event.getMessageId());
            String vendorMsgId = trimToNull(event.getVendorMsgId());
            if (messageId == null && vendorMsgId != null) {
                messageId = vendorMsgIdToMessageId.get(vendorMsgId);
            }
            if (messageId == null && vendorMsgId == null) {
                skippedInvalidCount++;
                log.error("[ALERT] 落库聚合跳过缺少 messageId 与 vendorMsgId 的事件: event={}", event);
                continue;
            }

            boolean createEvent = event.isCreateEvent();
            if (createEvent && !hasMandatoryCreateFields(messageId, event)) {
                skippedInvalidCount++;
                log.error("[ALERT] 落库聚合跳过缺少必填基础字段的 CREATE 事件: messageId={}, bizId={}, templateCode={}",
                        messageId, event.getBizId(), event.getTemplateCode());
                continue;
            }
            if (!createEvent && (event.getStatus() == MsgStatus.ACCEPTED || event.getStatus() == MsgStatus.SENDING)) {
                skippedInvalidCount++;
                log.warn("落库聚合跳过无推进意义的低状态 TRANSITION 事件: messageId={}, vendorMsgId={}, status={}",
                        messageId, vendorMsgId, event.getStatus());
                continue;
            }

            if (messageId != null) {
                MutableMergedEvent existing = byMessageId.get(messageId);
                if (existing == null) {
                    byMessageId.put(messageId, MutableMergedEvent.from(messageId, vendorMsgId, event));
                } else {
                    existing.merge(vendorMsgId, event);
                }
            } else {
                MutableMergedEvent existing = byVendorMsgIdOnly.get(vendorMsgId);
                if (existing == null) {
                    byVendorMsgIdOnly.put(vendorMsgId, MutableMergedEvent.from(null, vendorMsgId, event));
                } else {
                    existing.merge(vendorMsgId, event);
                }
            }
        }

        // Pass 3：拆分为 CREATE UPSERT / messageId 条件更新 / vendorMsgId 条件更新，并按主键顺序排列降低死锁风险
        List<MergedLogEvent> createEvents = new ArrayList<>();
        List<MergedLogEvent> messageIdTransitions = new ArrayList<>();
        for (MutableMergedEvent entry : byMessageId.values()) {
            MergedLogEvent snapshot = entry.toImmutable();
            if (snapshot.hasCreate()) {
                createEvents.add(snapshot);
            } else {
                messageIdTransitions.add(snapshot);
            }
        }

        List<MergedLogEvent> vendorMsgIdTransitions = new ArrayList<>(byVendorMsgIdOnly.size());
        for (MutableMergedEvent entry : byVendorMsgIdOnly.values()) {
            vendorMsgIdTransitions.add(entry.toImmutable());
        }

        createEvents.sort(Comparator.comparing(MergedLogEvent::messageId));
        messageIdTransitions.sort(Comparator.comparing(MergedLogEvent::messageId));
        vendorMsgIdTransitions.sort(Comparator.comparing(MergedLogEvent::vendorMsgId));

        return new AggregatedBatch(
                List.copyOf(createEvents),
                List.copyOf(messageIdTransitions),
                List.copyOf(vendorMsgIdTransitions),
                skippedInvalidCount);
    }

    private static boolean hasMandatoryCreateFields(String messageId, MsgLogEvent event) {
        return messageId != null
                && StringUtils.hasText(event.getBizId())
                && StringUtils.hasText(event.getTemplateCode())
                && StringUtils.hasText(event.getReceiver())
                && StringUtils.hasText(event.getRenderedContent());
    }

    private static String normalizeFailReasonForStatus(int status, String rawFailReason) {
        if (status == MsgStatus.FAILED) {
            return FailReasonHelper.normalize(rawFailReason, DEFAULT_FAILED_REASON);
        }
        if (status == MsgStatus.UNKNOWN) {
            return FailReasonHelper.normalize(rawFailReason, DEFAULT_UNKNOWN_REASON);
        }
        return null;
    }

    private static int safeRedeliveryCount(Integer value) {
        return value == null || value < 0 ? 0 : value;
    }

    private static String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    /**
     * 批次内聚合后的不可变结果视图。
     */
    record AggregatedBatch(List<MergedLogEvent> createEvents,
                           List<MergedLogEvent> messageIdTransitions,
                           List<MergedLogEvent> vendorMsgIdTransitions,
                           int skippedInvalidCount) {

        static final AggregatedBatch EMPTY = new AggregatedBatch(List.of(), List.of(), List.of(), 0);

        int totalMergedCount() {
            return createEvents.size() + messageIdTransitions.size() + vendorMsgIdTransitions.size();
        }
    }

    /**
     * 同一批次内聚合完成后的单条流水目标状态快照。
     */
    record MergedLogEvent(boolean hasCreate,
                          String messageId,
                          String bizId,
                          String templateCode,
                          String channelType,
                          Integer priority,
                          String receiver,
                          String renderedContent,
                          String vendorCode,
                          String vendorMsgId,
                          int status,
                          String failReason,
                          Integer errorCode,
                          Long expireAtMillis,
                          Long initialQueryDelaySeconds,
                          Boolean scheduleAutoRetry,
                          Long eventTimeMillis,
                          int redeliveryCount) {

        /**
         * 构造用于跨批次乱序兜底延迟重投的 {@link MsgLogEvent}（递增重投次数）。
         */
        MsgLogEvent toRedeliveryEvent(int nextRedeliveryCount) {
            return MsgLogEvent.builder()
                    .eventType(MsgLogEvent.TYPE_TRANSITION)
                    .messageId(messageId)
                    .vendorCode(vendorCode)
                    .vendorMsgId(vendorMsgId)
                    .status(status)
                    .failReason(failReason)
                    .errorCode(errorCode)
                    .initialQueryDelaySeconds(initialQueryDelaySeconds)
                    .scheduleAutoRetry(scheduleAutoRetry)
                    .eventTimeMillis(eventTimeMillis != null ? eventTimeMillis : System.currentTimeMillis())
                    .redeliveryCount(nextRedeliveryCount)
                    .build();
        }
    }

    private static final class MutableMergedEvent {

        private boolean hasCreate;
        private final String messageId;
        private String bizId;
        private String templateCode;
        private String channelType;
        private Integer priority;
        private String receiver;
        private String renderedContent;
        private String vendorCode;
        private String vendorMsgId;
        private int status;
        private String failReason;
        private Integer errorCode;
        private Long expireAtMillis;
        private Long initialQueryDelaySeconds;
        private Boolean scheduleAutoRetry;
        private Long eventTimeMillis;
        private int redeliveryCount;

        private MutableMergedEvent(String messageId) {
            this.messageId = messageId;
        }

        private static MutableMergedEvent from(String resolvedMessageId, String resolvedVendorMsgId, MsgLogEvent event) {
            MutableMergedEvent merged = new MutableMergedEvent(resolvedMessageId);
            merged.status = event.getStatus();
            merged.vendorCode = trimToNull(event.getVendorCode());
            merged.vendorMsgId = resolvedVendorMsgId;
            merged.eventTimeMillis = event.getEventTimeMillis();
            merged.redeliveryCount = safeRedeliveryCount(event.getRedeliveryCount());

            if (event.isCreateEvent()) {
                merged.absorbCreateFields(event);
            }
            merged.applyStatusSpecificFields(merged.status, event);
            return merged;
        }

        private void merge(String resolvedVendorMsgId, MsgLogEvent incoming) {
            this.redeliveryCount = Math.max(this.redeliveryCount, safeRedeliveryCount(incoming.getRedeliveryCount()));
            if (incoming.getEventTimeMillis() != null
                    && (this.eventTimeMillis == null || incoming.getEventTimeMillis() > this.eventTimeMillis)) {
                this.eventTimeMillis = incoming.getEventTimeMillis();
            }

            // 无论顺序如何（如 30 先到、10 后到），同一批次内必须完整吸收 CREATE 携带的基础字段
            if (incoming.isCreateEvent()) {
                absorbCreateFields(incoming);
            }

            int incomingStatus = incoming.getStatus();
            if (canTransition(this.status, incomingStatus)) {
                this.status = incomingStatus;
                backfillVendorFields(trimToNull(incoming.getVendorCode()), resolvedVendorMsgId);
                applyStatusSpecificFields(incomingStatus, incoming);
                return;
            }

            // 终态冲突（30 vs 40 或 40 vs 30）完全忽略，禁止交叉污染通道信息或失败原因；
            // 同向或低阶非冲突事件（如 30 先到缺 vendorMsgId、20 后到补全）允许补齐缺失的供应商字段
            if (!isConflictingTerminal(this.status, incomingStatus)) {
                backfillVendorFields(trimToNull(incoming.getVendorCode()), resolvedVendorMsgId);
            }
        }

        private void absorbCreateFields(MsgLogEvent event) {
            this.hasCreate = true;
            if (this.bizId == null) {
                this.bizId = trimToNull(event.getBizId());
            }
            if (this.templateCode == null) {
                this.templateCode = trimToNull(event.getTemplateCode());
            }
            if (this.channelType == null) {
                this.channelType = trimToNull(event.getChannelType());
            }
            if (this.priority == null) {
                this.priority = event.getPriority();
            }
            if (this.receiver == null) {
                this.receiver = trimToNull(event.getReceiver());
            }
            if (this.renderedContent == null) {
                this.renderedContent = event.getRenderedContent();
            }
            if (this.expireAtMillis == null) {
                this.expireAtMillis = event.getExpireAtMillis();
            }
        }

        private void backfillVendorFields(String incomingVendorCode, String incomingVendorMsgId) {
            if (this.vendorCode == null && incomingVendorCode != null) {
                this.vendorCode = incomingVendorCode;
            }
            if (this.vendorMsgId == null && incomingVendorMsgId != null) {
                this.vendorMsgId = incomingVendorMsgId;
            }
        }

        private void applyStatusSpecificFields(int targetStatus, MsgLogEvent source) {
            if (targetStatus == MsgStatus.FAILED) {
                this.failReason = normalizeFailReasonForStatus(targetStatus, source.getFailReason());
                this.errorCode = source.getErrorCode();
                this.scheduleAutoRetry = source.getScheduleAutoRetry();
                this.initialQueryDelaySeconds = null;
            } else if (targetStatus == MsgStatus.UNKNOWN) {
                this.failReason = normalizeFailReasonForStatus(targetStatus, source.getFailReason());
                this.errorCode = source.getErrorCode();
                this.initialQueryDelaySeconds = source.getInitialQueryDelaySeconds();
                this.scheduleAutoRetry = null;
            } else {
                // 10 / 15 / 20 / 30 均不保留失败原因、错误码及超时/重投调度信息
                this.failReason = null;
                this.errorCode = null;
                this.initialQueryDelaySeconds = null;
                this.scheduleAutoRetry = null;
            }
        }

        private MergedLogEvent toImmutable() {
            return new MergedLogEvent(
                    hasCreate,
                    messageId,
                    bizId,
                    templateCode,
                    channelType,
                    priority,
                    receiver,
                    renderedContent,
                    vendorCode,
                    vendorMsgId,
                    status,
                    failReason,
                    errorCode,
                    expireAtMillis,
                    initialQueryDelaySeconds,
                    scheduleAutoRetry,
                    eventTimeMillis,
                    redeliveryCount);
        }
    }
}
