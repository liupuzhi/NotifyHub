package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.channel.EmailChannelSender;
import com.notifyhub.core.channel.SmsChannelSender;
import com.notifyhub.core.client.VendorClient;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.dto.VendorDeliveryQueryResp;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.mq.MessageDispatchExecutor;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MqTopics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 中间态消息全链路扫尾与主动对账任务，覆盖全部 4 种非终态：
 *
 * <ul>
 *   <li>{@code 10 已受理}：已过期（如验证码超过有效发送时间）直接作废转 {@code 40} 绝不补发；
 *       未过期且滞留超时的记录通过普通 {@code syncSend} 补偿重投回对应 Topic（最多重试配置上限次），
 *       达上限后转 {@code 40 + manual_review=1} 并告警。</li>
 *   <li>{@code 15 发送中}：消费者抢占后失联，结果未知；超时转 {@code 45 结果未知 + manual_review=1}。</li>
 *   <li>{@code 20 通道已受理}：仅针对依赖异步回执的短信渠道，超期未收到回执时主动向供应商查单对账，
 *       按阶梯退避收敛至 {@code 30/40} 或升级 {@code manual_review=1}。</li>
 *   <li>{@code 45 结果未知}：转 {@code 40} 前先向供应商主动反查一次——已送达修正为 {@code 30}，
 *       受理中转回 {@code 20} 继续跟踪，确认未受理时按有效期决定安全重投或作废失败，查询不可达时兜底转 {@code 40}。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StuckStatusReaper {

    static final String UNKNOWN_TIMEOUT_FAIL_REASON = "超时未收到供应商回执，结果无法确认";
    static final String SENDING_TIMEOUT_FAIL_REASON = "抢占发送权后未完成外发，结果未知，待人工核对";
    static final String ACCEPTED_REQUEUE_EXHAUSTED_REASON = "消息长期滞留已受理态，补偿重投达到上限，待人工核对";
    static final String ACCEPTED_ROUTE_MISSING_REASON = "消息长期滞留已受理态且缺少路由快照，待人工核对";
    static final String VENDOR_QUERY_EXHAUSTED_REASON = "通道受理后多次主动反查仍未确认终态，待人工核对";
    static final String VENDOR_RECORD_NOT_FOUND_REASON = "通道已受理记录主动反查未命中供应商记录，待人工核对";
    static final String UNKNOWN_VENDOR_NOT_FOUND_REASON = "主动反查确认供应商未受理，转终态失败";

    private static final int MANUAL_REVIEW_REQUIRED = 1;

    private final MsgRecordMapper msgRecordMapper;
    private final StatusReaperProperties properties;
    private final RocketMQTemplate rocketMQTemplate;
    private final TemplateCacheService templateCacheService;
    private final VendorClient vendorClient;
    private final CallbackService callbackService;

    /**
     * 周期性执行全部中间态兜底与主动对账；各阶段独立捕获异常，防止单段故障阻断其余状态收敛。
     */
    @Scheduled(fixedDelayString = "${notify.status.reap-interval-ms:60000}")
    public void reapExpiredStatuses() {
        int expiredAccepted = runIsolated("10 过期作废", this::reapExpiredAccepted);
        int requeuedAccepted = runIsolated("10 滞留重投", this::requeueStaleAccepted);
        int markedSending = runIsolated("15 超时转未知", this::markStaleSendingAsUnknown);
        int reconciledVendor = runIsolated("20 主动反查", this::reconcileStaleVendorAccepted);
        int resolvedUnknown = runIsolated("45 查单与收割", this::reapExpiredUnknown);

        if (expiredAccepted > 0 || requeuedAccepted > 0 || markedSending > 0
                || reconciledVendor > 0 || resolvedUnknown > 0) {
            log.info("扫尾与对账完成：10过期作废={}，10滞留处理={}，15转未知={}，20反查处理={}，45收割/收敛={}",
                    expiredAccepted, requeuedAccepted, markedSending, reconciledVendor, resolvedUnknown);
        }
    }

    /**
     * 清理已超过有效发送截止时间的 {@code 10 已受理} 记录（例如断电/积压导致过期的验证码）：
     * 直接落 {@code 40 + MESSAGE_EXPIRED} 并告警，绝不补发打扰用户。
     */
    public int reapExpiredAccepted() {
        List<MsgRecord> expired = msgRecordMapper.selectExpiredAccepted(effectiveBatchSize());
        int count = 0;
        for (MsgRecord record : expired) {
            int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .eq(MsgRecord::getId, record.getId())
                    .eq(MsgRecord::getStatus, MsgStatus.ACCEPTED)
                    .set(MsgRecord::getStatus, MsgStatus.FAILED)
                    .set(MsgRecord::getErrorCode, ErrorCode.MESSAGE_EXPIRED.getCode())
                    .set(MsgRecord::getFailReason, MessageDispatchExecutor.EXPIRED_FAIL_REASON)
                    .set(MsgRecord::getManualReview, 0));
            if (affected > 0) {
                count++;
                log.error("[ALERT] 10 已受理消息超过有效发送时间，已直接作废绝不补发: messageId={}, templateCode={}, expireTime={}",
                        record.getMessageId(), record.getTemplateCode(), record.getExpireTime());
            }
        }
        return count;
    }

    /**
     * 扫尾滞留超时且未过期的 {@code 10 已受理} 记录：
     * <ul>
     *   <li>未达补偿上限：CAS 递增 {@code requeue_count} 并用普通 {@code syncSend} 补投回原 Topic；</li>
     *   <li>已达补偿上限或缺少路由信息：转 {@code 40 + manual_review=1} 并输出 {@code [ALERT]}。</li>
     * </ul>
     */
    public int requeueStaleAccepted() {
        List<MsgRecord> stale = msgRecordMapper.selectStaleAccepted(
                properties.getAcceptedTimeoutSeconds(), effectiveBatchSize());
        int handled = 0;
        for (MsgRecord record : stale) {
            int currentCount = record.getRequeueCount() == null ? 0 : record.getRequeueCount();
            if (currentCount >= properties.getMaxAcceptedRequeueCount()) {
                if (markAcceptedFailedForReview(record, ACCEPTED_REQUEUE_EXHAUSTED_REASON)) {
                    handled++;
                }
                continue;
            }

            RouteInfo route = resolveRoute(record);
            if (route == null) {
                if (markAcceptedFailedForReview(record, ACCEPTED_ROUTE_MISSING_REASON)) {
                    handled++;
                }
                continue;
            }

            // CAS 乐观锁：同时防止多实例重复补投，并由 MySQL 二次校验 expire_time >= NOW()
            int claimed = msgRecordMapper.claimAcceptedForRequeue(record.getId(), currentCount);
            if (claimed == 0) {
                continue;
            }

            handled++;
            String topic = MqTopics.resolveTopic(route.channelType(), route.priority());
            MessageDispatchTask task = buildDispatchTask(record, route);
            dispatchPlainCompensation(topic, task, currentCount + 1);
        }
        return handled;
    }

    /**
     * 把长期停留在 {@code 15 发送中} 的记录转成 {@code 45 结果未知}，并标记人工介入。
     */
    public int markStaleSendingAsUnknown() {
        List<MsgRecord> stuck = msgRecordMapper.selectStaleSending(
                properties.getSendingTimeoutSeconds(), effectiveBatchSize());
        int marked = 0;
        for (MsgRecord record : stuck) {
            int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .eq(MsgRecord::getId, record.getId())
                    .eq(MsgRecord::getStatus, MsgStatus.SENDING)
                    .set(MsgRecord::getStatus, MsgStatus.UNKNOWN)
                    .set(MsgRecord::getFailReason, SENDING_TIMEOUT_FAIL_REASON)
                    .set(MsgRecord::getManualReview, MANUAL_REVIEW_REQUIRED));
            if (affected > 0) {
                marked++;
                log.error("[ALERT] 15 发送中长时间未回写，转结果未知，待核对: messageId={}",
                        record.getMessageId());
            }
        }
        return marked;
    }

    /**
     * 对超时未收到回执的 {@code 20 通道已受理} 短信记录发起主动查单对账（Push + Pull 闭环）。
     */
    public int reconcileStaleVendorAccepted() {
        if (!properties.isVendorQueryEnabled()) {
            return 0;
        }
        List<MsgRecord> pending = msgRecordMapper.selectStaleVendorAcceptedForQuery(
                properties.getVendorAcceptedTimeoutSeconds(), effectiveBatchSize());
        int handled = 0;
        for (MsgRecord record : pending) {
            if (reconcileSingleVendorAccepted(record)) {
                handled++;
            }
        }
        return handled;
    }

    /**
     * 处理超过等待窗口的 {@code 45 结果未知} 记录：
     * 短信渠道先主动反查供应商，根据权威结果收敛到 {@code 30/20/40}（未受理且未过期可安全补投），
     * 查单关闭、不可达或无回执渠道（如 EMAIL）则回落到 {@code 40 终态失败}。
     */
    public int reapExpiredUnknown() {
        List<MsgRecord> expired = msgRecordMapper.selectExpiredUnknown(
                properties.getUnknownTimeoutSeconds(), effectiveBatchSize());
        int resolved = 0;
        for (MsgRecord record : expired) {
            if (resolveSingleExpiredUnknown(record)) {
                resolved++;
            }
        }
        return resolved;
    }

    private boolean reconcileSingleVendorAccepted(MsgRecord record) {
        int currentAttempts = record.getQueryCount() == null ? 0 : record.getQueryCount();
        VendorDeliveryQueryResp resp = vendorClient.queryDeliveryStatus(record.getVendorCode(), record.getMessageId());
        if (resp == null) {
            return handleVendorAcceptedPendingOrUnavailable(record, currentAttempts, "查单请求失败");
        }

        String status = resp.getDeliveryStatus();
        if (VendorDeliveryQueryResp.STATUS_DELIVERED.equalsIgnoreCase(status)) {
            boolean updated = callbackService.applyDeliveryResult(
                    record, resp.getVendorCode(), resp.getVendorMsgId(), true, null);
            if (updated) {
                log.info("20 主动反查确认已送达，收敛为 30: messageId={}, vendorMsgId={}",
                        record.getMessageId(), resp.getVendorMsgId());
            }
            return updated;
        }
        if (VendorDeliveryQueryResp.STATUS_FAILED.equalsIgnoreCase(status)) {
            boolean updated = callbackService.applyDeliveryResult(
                    record, resp.getVendorCode(), resp.getVendorMsgId(), false, resp.getFailReason());
            if (updated) {
                log.info("20 主动反查确认投递失败，收敛为 40: messageId={}, reason={}",
                        record.getMessageId(), resp.getFailReason());
            }
            return updated;
        }
        if (VendorDeliveryQueryResp.STATUS_NOT_FOUND.equalsIgnoreCase(status)) {
            int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .eq(MsgRecord::getId, record.getId())
                    .eq(MsgRecord::getStatus, MsgStatus.VENDOR_ACCEPTED)
                    .set(MsgRecord::getQueryCount, currentAttempts + 1)
                    .set(MsgRecord::getNextQueryTime, null)
                    .set(MsgRecord::getManualReview, MANUAL_REVIEW_REQUIRED)
                    .set(MsgRecord::getFailReason, VENDOR_RECORD_NOT_FOUND_REASON));
            if (affected > 0) {
                log.error("[ALERT] 20 通道已受理记录在供应商侧未查到，已标记人工核对: messageId={}, vendorCode={}",
                        record.getMessageId(), record.getVendorCode());
                return true;
            }
            return false;
        }

        // PENDING 或未识别非终态：按阶梯退避安排下次反查，超限后标人工介入
        return handleVendorAcceptedPendingOrUnavailable(record, currentAttempts, "供应商仍处于 PENDING");
    }

    private boolean handleVendorAcceptedPendingOrUnavailable(MsgRecord record, int currentAttempts, String detail) {
        int nextAttempt = currentAttempts + 1;
        if (nextAttempt >= properties.getMaxVendorQueryAttempts()) {
            int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .eq(MsgRecord::getId, record.getId())
                    .eq(MsgRecord::getStatus, MsgStatus.VENDOR_ACCEPTED)
                    .eq(MsgRecord::getQueryCount, currentAttempts)
                    .set(MsgRecord::getQueryCount, nextAttempt)
                    .set(MsgRecord::getNextQueryTime, null)
                    .set(MsgRecord::getManualReview, MANUAL_REVIEW_REQUIRED)
                    .set(MsgRecord::getFailReason, VENDOR_QUERY_EXHAUSTED_REASON));
            if (affected > 0) {
                log.error("[ALERT] 20 主动反查达到上限仍无终态，已标记人工核对: messageId={}, attempts={}, detail={}",
                        record.getMessageId(), nextAttempt, detail);
                return true;
            }
            return false;
        }

        long delaySeconds = properties.resolveNextQueryBackoffSeconds(nextAttempt);
        int affected = msgRecordMapper.scheduleNextVendorQuery(record.getId(), currentAttempts, delaySeconds);
        if (affected > 0) {
            log.info("20 主动反查暂未收敛，按阶梯退避延后重试: messageId={}, attempt={}, nextDelaySec={}, detail={}",
                    record.getMessageId(), nextAttempt, delaySeconds, detail);
            return true;
        }
        return false;
    }

    private boolean resolveSingleExpiredUnknown(MsgRecord record) {
        if (properties.isVendorQueryEnabled() && isQueryableSmsRecord(record)) {
            VendorDeliveryQueryResp resp =
                    vendorClient.queryDeliveryStatus(record.getVendorCode(), record.getMessageId());
            if (resp != null) {
                return applyUnknownQueryResponse(record, resp);
            }
        }
        return fallbackReapUnknownToFailed(record);
    }

    private boolean applyUnknownQueryResponse(MsgRecord record, VendorDeliveryQueryResp resp) {
        String status = resp.getDeliveryStatus();
        if (VendorDeliveryQueryResp.STATUS_DELIVERED.equalsIgnoreCase(status)) {
            boolean updated = callbackService.applyDeliveryResult(
                    record, resp.getVendorCode(), resp.getVendorMsgId(), true, null);
            if (updated) {
                log.info("45 收割前主动反查确认已送达，修正为 30（避免误判失败与重复补发）: messageId={}, vendorMsgId={}",
                        record.getMessageId(), resp.getVendorMsgId());
            }
            return updated;
        }
        if (VendorDeliveryQueryResp.STATUS_FAILED.equalsIgnoreCase(status)) {
            boolean updated = callbackService.applyDeliveryResult(
                    record, resp.getVendorCode(), resp.getVendorMsgId(), false, resp.getFailReason());
            if (updated) {
                log.info("45 收割前主动反查确认投递失败，转 40: messageId={}, reason={}",
                        record.getMessageId(), resp.getFailReason());
            }
            return updated;
        }
        if (VendorDeliveryQueryResp.STATUS_PENDING.equalsIgnoreCase(status)) {
            long delaySeconds = properties.resolveNextQueryBackoffSeconds(1);
            int affected = msgRecordMapper.transitionUnknownToVendorAccepted(
                    record.getId(), resp.getVendorCode(), resp.getVendorMsgId(), delaySeconds);
            if (affected > 0) {
                log.info("45 收割前主动反查确认供应商已受理，转回 20 持续跟踪: messageId={}, vendorMsgId={}",
                        record.getMessageId(), resp.getVendorMsgId());
                return true;
            }
            return false;
        }
        if (VendorDeliveryQueryResp.STATUS_NOT_FOUND.equalsIgnoreCase(status)) {
            return handleUnknownVendorNotFound(record);
        }
        return fallbackReapUnknownToFailed(record);
    }

    private boolean handleUnknownVendorNotFound(MsgRecord record) {
        LocalDateTime expireTime = record.getExpireTime();
        if (expireTime != null && !expireTime.isAfter(LocalDateTime.now())) {
            int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .eq(MsgRecord::getId, record.getId())
                    .eq(MsgRecord::getStatus, MsgStatus.UNKNOWN)
                    .set(MsgRecord::getStatus, MsgStatus.FAILED)
                    .set(MsgRecord::getErrorCode, ErrorCode.MESSAGE_EXPIRED.getCode())
                    .set(MsgRecord::getFailReason, MessageDispatchExecutor.EXPIRED_FAIL_REASON)
                    .set(MsgRecord::getManualReview, 0));
            if (affected > 0) {
                log.error("[ALERT] 45 反查确认供应商未受理且消息已过期，直接作废绝不补发: messageId={}, expireTime={}",
                        record.getMessageId(), expireTime);
                return true;
            }
            return false;
        }

        int currentRequeueCount = record.getRequeueCount() == null ? 0 : record.getRequeueCount();
        RouteInfo route = resolveRoute(record);
        if (expireTime != null && route != null && currentRequeueCount < properties.getMaxAcceptedRequeueCount()) {
            int claimed = msgRecordMapper.claimUnknownForRequeue(record.getId(), currentRequeueCount);
            if (claimed > 0) {
                String topic = MqTopics.resolveTopic(route.channelType(), route.priority());
                MessageDispatchTask task = buildDispatchTask(record, route);
                dispatchPlainCompensation(topic, task, currentRequeueCount + 1);
                log.info("45 反查确认供应商未受理且消息仍在有效期内，已安全退回 10 并补投: messageId={}, requeueCount={}",
                        record.getMessageId(), currentRequeueCount + 1);
                return true;
            }
        }

        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, record.getId())
                .eq(MsgRecord::getStatus, MsgStatus.UNKNOWN)
                .set(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getFailReason, UNKNOWN_VENDOR_NOT_FOUND_REASON)
                .set(MsgRecord::getManualReview, 0));
        if (affected > 0) {
            log.warn("45 反查确认供应商未受理，转终态失败: messageId={}", record.getMessageId());
            return true;
        }
        return false;
    }

    private boolean fallbackReapUnknownToFailed(MsgRecord record) {
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, record.getId())
                .eq(MsgRecord::getStatus, MsgStatus.UNKNOWN)
                .set(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getFailReason, UNKNOWN_TIMEOUT_FAIL_REASON));
        if (affected > 0) {
            log.warn("超时未收到回执，转终态失败: messageId={}", record.getMessageId());
            return true;
        }
        return false;
    }

    private boolean markAcceptedFailedForReview(MsgRecord record, String failReason) {
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, record.getId())
                .eq(MsgRecord::getStatus, MsgStatus.ACCEPTED)
                .set(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getErrorCode, ErrorCode.SYSTEM_ERROR.getCode())
                .set(MsgRecord::getFailReason, failReason)
                .set(MsgRecord::getManualReview, MANUAL_REVIEW_REQUIRED));
        if (affected > 0) {
            log.error("[ALERT] 10 已受理扫尾转终态失败并标记人工介入: messageId={}, reason={}",
                    record.getMessageId(), failReason);
            return true;
        }
        return false;
    }

    private void dispatchPlainCompensation(String topic, MessageDispatchTask task, int attempt) {
        try {
            // 补偿重投必须使用普通 syncSend：流水记录已存在，不能复用会执行 INSERT 的事务消息发送器
            SendResult result = rocketMQTemplate.syncSend(topic, task);
            if (result != null && result.getSendStatus() == SendStatus.SEND_OK) {
                log.info("扫尾补偿重投 MQ 成功: messageId={}, topic={}, attempt={}, msgId={}",
                        task.getMessageId(), topic, attempt, result.getMsgId());
                return;
            }
            String sendStatus = result == null ? "null" : String.valueOf(result.getSendStatus());
            log.error("[ALERT] 扫尾补偿重投 MQ 状态异常: messageId={}, topic={}, attempt={}, sendStatus={}",
                    task.getMessageId(), topic, attempt, sendStatus);
        } catch (RuntimeException ex) {
            log.error("[ALERT] 扫尾补偿重投 MQ 失败，将在下一轮扫尾窗口重试: messageId={}, topic={}, attempt={}, error={}",
                    task.getMessageId(), topic, attempt, ex.getMessage(), ex);
        }
    }

    private RouteInfo resolveRoute(MsgRecord record) {
        if (StringUtils.hasText(record.getChannelType()) && record.getPriority() != null) {
            return new RouteInfo(record.getChannelType(), record.getPriority());
        }
        if (!StringUtils.hasText(record.getTemplateCode())) {
            return null;
        }
        try {
            MsgTemplate template = templateCacheService.getByTemplateCode(record.getTemplateCode());
            if (template == null || !StringUtils.hasText(template.getChannelType()) || template.getPriority() == null) {
                return null;
            }
            return new RouteInfo(template.getChannelType(), template.getPriority());
        } catch (RuntimeException ex) {
            log.warn("扫尾反查模板补全路由快照失败: messageId={}, templateCode={}, error={}",
                    record.getMessageId(), record.getTemplateCode(), ex.getMessage());
            return null;
        }
    }

    private MessageDispatchTask buildDispatchTask(MsgRecord record, RouteInfo route) {
        return MessageDispatchTask.builder()
                .messageId(record.getMessageId())
                .bizId(record.getBizId())
                .templateCode(record.getTemplateCode())
                .channelType(route.channelType())
                .priority(route.priority())
                .receiver(record.getReceiver())
                .renderedContent(record.getRenderedContent())
                .createdAtMillis(MessageDispatchTask.toEpochMillis(record.getCreateTime()))
                .expireAtMillis(MessageDispatchTask.toEpochMillis(record.getExpireTime()))
                .build();
    }

    private boolean isQueryableSmsRecord(MsgRecord record) {
        if (EmailChannelSender.EMAIL_VENDOR_CODE.equals(record.getVendorCode())) {
            return false;
        }
        return !StringUtils.hasText(record.getChannelType())
                || SmsChannelSender.CHANNEL_SMS.equals(record.getChannelType());
    }

    private int effectiveBatchSize() {
        return Math.max(1, properties.getBatchSize());
    }

    private int runIsolated(String stageName, java.util.function.IntSupplier action) {
        try {
            return action.getAsInt();
        } catch (RuntimeException ex) {
            log.error("[ALERT] 扫尾阶段执行异常（已隔离，不影响后续阶段）: stage={}, error={}",
                    stageName, ex.getMessage(), ex);
            return 0;
        }
    }

    private record RouteInfo(String channelType, Integer priority) {
    }
}
