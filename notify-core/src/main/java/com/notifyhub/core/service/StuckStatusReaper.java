package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.batch.TaskCancelChecker;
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
import com.notifyhub.core.mq.BatchDispatchProcessor;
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
 * 中间态扫尾、主动对账与低优/邮件全自动重投任务。
 *
 * <p>核心分类策略（消除常规人工兜底）：</p>
 * <ul>
 *   <li><strong>高优短信（验证码/强时效提醒，SMS + priority=1）</strong>：仅依靠 MQ 1s 快速重试，
 *       任何超时、滞留或重试耗尽一律直接丢弃落 {@code 40 (manual_review=0)} 并打 {@code [ALERT]}，绝不事后补发；
 *       对已交由供应商的 {@code 20/45} 仍允许反查修正为 {@code 30} 以保证账目准确。</li>
 *   <li><strong>低优短信（SMS + priority=2）与邮件（EMAIL）</strong>：全自动后台重投闭环——
 *       涵盖 {@code 10} 滞留、{@code 15} 卡死（邮件直投、低优短信经 {@code 45} 查单后未收敛重投）、
 *       {@code 20} 反查未命中及 {@code 40 (5000/5001/5002)} 阶梯退避重投；每次补投前校验有效期、群发撤回标记与总次数上限，
 *       达上限或过期后终止重试并落 {@code 40 (manual_review=0)}。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StuckStatusReaper {

    static final String HIGH_PRIORITY_STALE_DROP_REASON = "高优消息滞留超时，已直接丢弃不再补发";
    static final String HIGH_PRIORITY_SENDING_INTERRUPTED_REASON = "高优消息发送中断，等待回执/反查确认，过期不补发";
    static final String LOW_PRIORITY_SENDING_INTERRUPTED_REASON = "抢占发送权后未完成外发，等待回执/反查或自动重投";
    static final String UNKNOWN_TIMEOUT_FAIL_REASON = "超时未收到供应商回执，结果无法确认";
    static final String AUTO_RETRY_EXHAUSTED_REASON = "后台自动重投达到上限仍未成功，已放弃";
    static final String ROUTE_MISSING_FAIL_REASON = "消息缺少路由快照且无法回查模板，已放弃";
    static final String VENDOR_QUERY_EXHAUSTED_REASON = "通道受理后多次主动反查仍未确认终态，已终止追踪";
    static final String VENDOR_RECORD_NOT_FOUND_REASON = "主动反查未命中供应商受理记录，已放弃";

    private static final String BATCH_BIZ_ID_PREFIX = "TASK_";

    private final MsgRecordMapper msgRecordMapper;
    private final StatusReaperProperties properties;
    private final RocketMQTemplate rocketMQTemplate;
    private final TemplateCacheService templateCacheService;
    private final VendorClient vendorClient;
    private final CallbackService callbackService;
    private final TaskCancelChecker taskCancelChecker;

    /**
     * 周期性执行全链路扫尾、主动对账与低优/邮件自动重投；各阶段独立异常隔离。
     */
    @Scheduled(fixedDelayString = "${notify.status.reap-interval-ms:60000}")
    public void reapExpiredStatuses() {
        int expiredAccepted = runIsolated("10 过期作废", this::reapExpiredAccepted);
        int handledAccepted = runIsolated("10 滞留处理", this::requeueStaleAccepted);
        int handledSending = runIsolated("15 超时处理", this::markStaleSendingAsUnknown);
        int reconciledVendor = runIsolated("20 主动反查", this::reconcileStaleVendorAccepted);
        int resolvedUnknown = runIsolated("45 查单与收敛/重投", this::reapExpiredUnknown);
        int retriedFailed = runIsolated("40 阶梯自动重投", this::requeueFailedAutoRetryable);

        if (expiredAccepted > 0 || handledAccepted > 0 || handledSending > 0
                || reconciledVendor > 0 || resolvedUnknown > 0 || retriedFailed > 0) {
            log.info("扫尾与对账完成：10过期作废={}，10滞留={}，15超时={}，20反查={}，45收割/重投={}，40自动重投={}",
                    expiredAccepted, handledAccepted, handledSending, reconciledVendor, resolvedUnknown, retriedFailed);
        }
    }

    /**
     * 清理已超过有效发送截止时间的 {@code 10 已受理} 记录：直接作废落 {@code 40 + MESSAGE_EXPIRED}，绝不补发。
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
                    .set(MsgRecord::getManualReview, 0)
                    .set(MsgRecord::getNextRetryTime, null));
            if (affected > 0) {
                count++;
                log.error("[ALERT] 10 已受理消息超过有效发送时间，已直接作废绝不补发: messageId={}, templateCode={}, expireTime={}",
                        record.getMessageId(), record.getTemplateCode(), record.getExpireTime());
            }
        }
        return count;
    }

    /**
     * 处理滞留超时的 {@code 10 已受理} 记录：
     * <ul>
     *   <li>高优短信：直接丢弃落 {@code 40 (manual_review=0)}，绝不补发；</li>
     *   <li>低优短信与邮件：校验群发撤回标记与补投上限后，CAS 递增 {@code requeue_count} 并用普通 {@code syncSend} 重投。</li>
     * </ul>
     */
    public int requeueStaleAccepted() {
        List<MsgRecord> stale = msgRecordMapper.selectStaleAccepted(
                properties.getAcceptedTimeoutSeconds(), effectiveBatchSize());
        int handled = 0;
        for (MsgRecord record : stale) {
            RouteInfo route = resolveRoute(record);
            if (route == null) {
                if (dropRecordToFailed(record, MsgStatus.ACCEPTED,
                        ErrorCode.SYSTEM_ERROR.getCode(), ROUTE_MISSING_FAIL_REASON)) {
                    handled++;
                }
                continue;
            }

            if (StatusReaperProperties.isHighPrioritySms(route.channelType(), route.priority())) {
                if (dropRecordToFailed(record, MsgStatus.ACCEPTED,
                        ErrorCode.MESSAGE_EXPIRED.getCode(), HIGH_PRIORITY_STALE_DROP_REASON)) {
                    handled++;
                }
                continue;
            }

            if (isBatchCancelled(record)) {
                if (markRecordCancelled(record, MsgStatus.ACCEPTED)) {
                    handled++;
                }
                continue;
            }

            int currentCount = safeCount(record.getRequeueCount());
            if (currentCount >= properties.getMaxAcceptedRequeueCount()) {
                if (dropRecordToFailed(record, MsgStatus.ACCEPTED,
                        ErrorCode.SYSTEM_ERROR.getCode(), AUTO_RETRY_EXHAUSTED_REASON)) {
                    handled++;
                }
                continue;
            }

            int claimed = msgRecordMapper.claimAcceptedForRequeue(record.getId(), currentCount);
            if (claimed == 0) {
                continue;
            }
            handled++;
            dispatchPlainCompensation(MqTopics.resolveTopic(route.channelType(), route.priority()),
                    buildDispatchTask(record, route), currentCount + 1);
        }
        return handled;
    }

    /**
     * 处理滞留超时的 {@code 15 发送中} 记录：
     * <ul>
     *   <li>邮件（无异步回执/查单接口）：未过期且未达上限直接原子退回 {@code 10} 并自动重投；</li>
     *   <li>短信（高优/低优）：转 {@code 45 (manual_review=0)} 等待回执或下一阶段的供应商查单裁决。</li>
     * </ul>
     */
    public int markStaleSendingAsUnknown() {
        List<MsgRecord> stuck = msgRecordMapper.selectStaleSending(
                properties.getSendingTimeoutSeconds(), effectiveBatchSize());
        int handled = 0;
        for (MsgRecord record : stuck) {
            RouteInfo route = resolveRoute(record);
            if (route != null && EmailChannelSender.CHANNEL_EMAIL.equals(route.channelType())) {
                if (requeueOrDropEmailSending(record, route)) {
                    handled++;
                }
                continue;
            }

            boolean highPriority = route != null
                    && StatusReaperProperties.isHighPrioritySms(route.channelType(), route.priority());
            String reason = highPriority
                    ? HIGH_PRIORITY_SENDING_INTERRUPTED_REASON
                    : LOW_PRIORITY_SENDING_INTERRUPTED_REASON;
            int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .eq(MsgRecord::getId, record.getId())
                    .eq(MsgRecord::getStatus, MsgStatus.SENDING)
                    .set(MsgRecord::getStatus, MsgStatus.UNKNOWN)
                    .set(MsgRecord::getFailReason, reason)
                    .set(MsgRecord::getManualReview, 0));
            if (affected > 0) {
                handled++;
                log.error("[ALERT] 15 发送中长时间未回写，转 45 结果未知等待回执/反查: messageId={}, highPriority={}",
                        record.getMessageId(), highPriority);
            }
        }
        return handled;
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
     * <ul>
     *   <li>短信渠道先主动反查供应商：{@code DELIVERED → 30}、{@code FAILED → 40}、{@code PENDING → 20}；</li>
     *   <li>{@code NOT_FOUND}、查单不可达或邮件渠道：高优短信直接丢弃落 {@code 40 (manual_review=0)}；
     *       低优短信与邮件自动退回 {@code 10} 重投（受有效期、撤回标记与补投上限约束）。</li>
     * </ul>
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

    /**
     * 扫描到达阶梯重投时间的 {@code 40} 可重试失败记录（仅限低优短信与邮件，错误码 {@code 5000/5001/5002}），
     * 自动退回 {@code 10} 并重新投递 MQ，彻底取代人工补发。
     */
    public int requeueFailedAutoRetryable() {
        List<MsgRecord> due = msgRecordMapper.selectFailedDueForAutoRetry(effectiveBatchSize());
        int handled = 0;
        for (MsgRecord record : due) {
            RouteInfo route = resolveRoute(record);
            if (route == null || !StatusReaperProperties.isAutoRetryEligible(route.channelType(), route.priority())) {
                // 高优短信或缺少路由信息：清除调度时间，绝不自动重投
                clearNextRetryTime(record);
                continue;
            }

            if (isBatchCancelled(record)) {
                if (markRecordCancelled(record, MsgStatus.FAILED)) {
                    handled++;
                }
                continue;
            }

            if (isExpired(record)) {
                if (dropRecordToFailed(record, MsgStatus.FAILED,
                        ErrorCode.MESSAGE_EXPIRED.getCode(), MessageDispatchExecutor.EXPIRED_FAIL_REASON)) {
                    handled++;
                }
                continue;
            }

            int currentCount = safeCount(record.getRequeueCount());
            if (currentCount >= properties.getMaxAcceptedRequeueCount()) {
                if (dropRecordToFailed(record, MsgStatus.FAILED,
                        record.getErrorCode() != null ? record.getErrorCode() : ErrorCode.SYSTEM_ERROR.getCode(),
                        AUTO_RETRY_EXHAUSTED_REASON)) {
                    handled++;
                }
                continue;
            }

            int claimed = msgRecordMapper.claimFailedForAutoRetry(record.getId(), currentCount);
            if (claimed == 0) {
                continue;
            }
            handled++;
            dispatchPlainCompensation(MqTopics.resolveTopic(route.channelType(), route.priority()),
                    buildDispatchTask(record, route), currentCount + 1);
        }
        return handled;
    }

    private boolean requeueOrDropEmailSending(MsgRecord record, RouteInfo route) {
        if (isExpired(record)) {
            return dropRecordToFailed(record, MsgStatus.SENDING,
                    ErrorCode.MESSAGE_EXPIRED.getCode(), MessageDispatchExecutor.EXPIRED_FAIL_REASON);
        }
        int currentCount = safeCount(record.getRequeueCount());
        if (currentCount >= properties.getMaxAcceptedRequeueCount()) {
            return dropRecordToFailed(record, MsgStatus.SENDING,
                    ErrorCode.SYSTEM_ERROR.getCode(), AUTO_RETRY_EXHAUSTED_REASON);
        }
        int claimed = msgRecordMapper.claimSendingForRequeue(record.getId(), currentCount);
        if (claimed == 0) {
            return false;
        }
        dispatchPlainCompensation(MqTopics.EMAIL, buildDispatchTask(record, route), currentCount + 1);
        log.info("邮件 15 卡死已自动退回 10 并重投: messageId={}, requeueCount={}",
                record.getMessageId(), currentCount + 1);
        return true;
    }

    private boolean reconcileSingleVendorAccepted(MsgRecord record) {
        int currentAttempts = safeCount(record.getQueryCount());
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
            return handleVendorAcceptedNotFound(record);
        }

        return handleVendorAcceptedPendingOrUnavailable(record, currentAttempts, "供应商仍处于 PENDING");
    }

    private boolean handleVendorAcceptedNotFound(MsgRecord record) {
        RouteInfo route = resolveRoute(record);
        if (route != null && StatusReaperProperties.isAutoRetryEligible(route.channelType(), route.priority())) {
            if (isBatchCancelled(record)) {
                return markRecordCancelled(record, MsgStatus.VENDOR_ACCEPTED);
            }
            if (isExpired(record)) {
                return dropRecordToFailed(record, MsgStatus.VENDOR_ACCEPTED,
                        ErrorCode.MESSAGE_EXPIRED.getCode(), MessageDispatchExecutor.EXPIRED_FAIL_REASON);
            }
            int currentCount = safeCount(record.getRequeueCount());
            if (currentCount < properties.getMaxAcceptedRequeueCount()) {
                int claimed = msgRecordMapper.claimVendorAcceptedForRequeue(record.getId(), currentCount);
                if (claimed > 0) {
                    dispatchPlainCompensation(MqTopics.resolveTopic(route.channelType(), route.priority()),
                            buildDispatchTask(record, route), currentCount + 1);
                    log.info("低优 20 反查供应商未命中，已自动退回 10 重投: messageId={}, requeueCount={}",
                            record.getMessageId(), currentCount + 1);
                    return true;
                }
                return false;
            }
        }
        return dropRecordToFailed(record, MsgStatus.VENDOR_ACCEPTED, null, VENDOR_RECORD_NOT_FOUND_REASON);
    }

    private boolean handleVendorAcceptedPendingOrUnavailable(MsgRecord record, int currentAttempts, String detail) {
        int nextAttempt = currentAttempts + 1;
        if (nextAttempt >= properties.getMaxVendorQueryAttempts()) {
            int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .eq(MsgRecord::getId, record.getId())
                    .eq(MsgRecord::getStatus, MsgStatus.VENDOR_ACCEPTED)
                    .eq(MsgRecord::getQueryCount, currentAttempts)
                    .set(MsgRecord::getStatus, MsgStatus.FAILED)
                    .set(MsgRecord::getQueryCount, nextAttempt)
                    .set(MsgRecord::getNextQueryTime, null)
                    .set(MsgRecord::getNextRetryTime, null)
                    .set(MsgRecord::getManualReview, 0)
                    .set(MsgRecord::getFailReason, VENDOR_QUERY_EXHAUSTED_REASON));
            if (affected > 0) {
                log.error("[ALERT] 20 主动反查达到上限仍无终态，已终止追踪落 40: messageId={}, attempts={}, detail={}",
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
                String status = resp.getDeliveryStatus();
                if (VendorDeliveryQueryResp.STATUS_DELIVERED.equalsIgnoreCase(status)) {
                    boolean updated = callbackService.applyDeliveryResult(
                            record, resp.getVendorCode(), resp.getVendorMsgId(), true, null);
                    if (updated) {
                        log.info("45 收割前主动反查确认已送达，修正为 30: messageId={}, vendorMsgId={}",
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
            }
        }
        return resolveUnknownByPolicy(record);
    }

    /**
     * 45 超时未收敛（反查 NOT_FOUND、查单不可达/关闭、或邮件）的统一策略：
     * <ul>
     *   <li>高优短信：直接丢弃落 {@code 40 (manual_review=0)}，绝不重投；</li>
     *   <li>低优短信与邮件：未撤回、未过期且未达补投上限时自动退回 {@code 10} 重投（低优短信依赖供应商幂等防重）。</li>
     * </ul>
     */
    private boolean resolveUnknownByPolicy(MsgRecord record) {
        RouteInfo route = resolveRoute(record);
        if (route != null && StatusReaperProperties.isHighPrioritySms(route.channelType(), route.priority())) {
            Integer errorCode = isExpired(record) ? ErrorCode.MESSAGE_EXPIRED.getCode() : null;
            String reason = isExpired(record) ? MessageDispatchExecutor.EXPIRED_FAIL_REASON : UNKNOWN_TIMEOUT_FAIL_REASON;
            return dropRecordToFailed(record, MsgStatus.UNKNOWN, errorCode, reason);
        }

        if (route != null && StatusReaperProperties.isAutoRetryEligible(route.channelType(), route.priority())) {
            if (isBatchCancelled(record)) {
                return markRecordCancelled(record, MsgStatus.UNKNOWN);
            }
            if (isExpired(record)) {
                return dropRecordToFailed(record, MsgStatus.UNKNOWN,
                        ErrorCode.MESSAGE_EXPIRED.getCode(), MessageDispatchExecutor.EXPIRED_FAIL_REASON);
            }
            int currentCount = safeCount(record.getRequeueCount());
            if (currentCount < properties.getMaxAcceptedRequeueCount()) {
                int claimed = msgRecordMapper.claimUnknownForRequeue(record.getId(), currentCount);
                if (claimed > 0) {
                    dispatchPlainCompensation(MqTopics.resolveTopic(route.channelType(), route.priority()),
                            buildDispatchTask(record, route), currentCount + 1);
                    log.info("45 超时未收敛且允许自动重投，已退回 10 并补投: messageId={}, channel={}, requeueCount={}",
                            record.getMessageId(), route.channelType(), currentCount + 1);
                    return true;
                }
                return false;
            }
            return dropRecordToFailed(record, MsgStatus.UNKNOWN,
                    ErrorCode.SYSTEM_ERROR.getCode(), AUTO_RETRY_EXHAUSTED_REASON);
        }

        return dropRecordToFailed(record, MsgStatus.UNKNOWN, null, UNKNOWN_TIMEOUT_FAIL_REASON);
    }

    private boolean dropRecordToFailed(MsgRecord record, int expectedStatus, Integer errorCode, String failReason) {
        var update = Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, record.getId())
                .eq(MsgRecord::getStatus, expectedStatus)
                .set(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getFailReason, failReason)
                .set(MsgRecord::getManualReview, 0)
                .set(MsgRecord::getNextQueryTime, null)
                .set(MsgRecord::getNextRetryTime, null);
        if (errorCode != null) {
            update.set(MsgRecord::getErrorCode, errorCode);
        }
        int affected = msgRecordMapper.update(null, update);
        if (affected > 0) {
            log.error("[ALERT] 消息已转终态失败不再补发: messageId={}, fromStatus={}, errorCode={}, reason={}",
                    record.getMessageId(), expectedStatus, errorCode, failReason);
            return true;
        }
        return false;
    }

    private boolean markRecordCancelled(MsgRecord record, int expectedStatus) {
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, record.getId())
                .eq(MsgRecord::getStatus, expectedStatus)
                .set(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getErrorCode, null)
                .set(MsgRecord::getFailReason, BatchDispatchProcessor.TASK_CANCELLED_REASON)
                .set(MsgRecord::getManualReview, 0)
                .set(MsgRecord::getNextQueryTime, null)
                .set(MsgRecord::getNextRetryTime, null));
        if (affected > 0) {
            log.info("命中群发任务撤回标记，中止自动补投并落 40: messageId={}, bizId={}",
                    record.getMessageId(), record.getBizId());
            return true;
        }
        return false;
    }

    private void clearNextRetryTime(MsgRecord record) {
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, record.getId())
                .eq(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getNextRetryTime, null)
                .set(MsgRecord::getManualReview, 0));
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
        if (EmailChannelSender.EMAIL_VENDOR_CODE.equals(record.getVendorCode())) {
            return new RouteInfo(EmailChannelSender.CHANNEL_EMAIL, 2);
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

    private boolean isBatchCancelled(MsgRecord record) {
        if (taskCancelChecker == null || !StringUtils.hasText(record.getBizId())) {
            return false;
        }
        String bizId = record.getBizId();
        if (!bizId.startsWith(BATCH_BIZ_ID_PREFIX)) {
            return false;
        }
        int lastUnderscore = bizId.lastIndexOf('_');
        if (lastUnderscore <= BATCH_BIZ_ID_PREFIX.length()) {
            return false;
        }
        String taskId = bizId.substring(0, lastUnderscore);
        try {
            return taskCancelChecker.isCancelled(taskId);
        } catch (RuntimeException ex) {
            log.warn("校验群发撤回状态失败，保守继续判断: taskId={}, error={}", taskId, ex.getMessage());
            return false;
        }
    }

    private boolean isExpired(MsgRecord record) {
        LocalDateTime expireTime = record.getExpireTime();
        return expireTime != null && !expireTime.isAfter(LocalDateTime.now());
    }

    private boolean isQueryableSmsRecord(MsgRecord record) {
        if (EmailChannelSender.EMAIL_VENDOR_CODE.equals(record.getVendorCode())) {
            return false;
        }
        return !StringUtils.hasText(record.getChannelType())
                || SmsChannelSender.CHANNEL_SMS.equals(record.getChannelType());
    }

    private int safeCount(Integer value) {
        return value == null ? 0 : value;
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
