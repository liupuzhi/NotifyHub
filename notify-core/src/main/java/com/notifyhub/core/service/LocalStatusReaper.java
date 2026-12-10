package com.notifyhub.core.service;

import com.notifyhub.core.channel.EmailChannelSender;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.StatusReaperConfig;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.mq.MessageDispatchExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * 纯本地中间态扫尾与自动补投任务（仅访问本地 DB + MQ，不发起外部供应商 HTTP 调用）。
 *
 * <p>运行在独立调度线程上，避免外部查单抖动拖死本地过期作废与补偿流程；覆盖：</p>
 * <ul>
 *   <li>{@code 10} 过期作废：超过 {@code expire_time} 一律直接落 {@code 40 (4012)}；</li>
 *   <li>{@code 10} 滞留处理：高优直弃落 {@code 40 (5000)}，低优/邮件经统一护栏补投；</li>
 *   <li>{@code 15} 发送中超时：邮件走统一护栏直退 {@code 10} 重投；短信转 {@code 45 (5003)} 并设
 *       {@code next_query_time = NOW()} 交由 {@link DeliveryReconciler} 立即首查；</li>
 *   <li>{@code 45} 邮件兜底：无外部查单接口的邮件走统一护栏退回 {@code 10} 重投；</li>
 *   <li>{@code 40 (5000/5001/5002)} 到点自动重投：低优/邮件走统一护栏退回 {@code 10} 补投。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocalStatusReaper {

    static final String HIGH_PRIORITY_SENDING_INTERRUPTED_REASON = "高优消息发送中断，已转结果未知等待回执/反查，过期不补发";
    static final String LOW_PRIORITY_SENDING_INTERRUPTED_REASON = "抢占发送权后未完成外发，已转结果未知等待回执/反查";

    private final MsgRecordMapper msgRecordMapper;
    private final StatusReaperProperties properties;
    private final CompensationPolicy compensationPolicy;

    /**
     * 周期性执行本地中间态扫尾；各阶段独立异常隔离。
     */
    @Scheduled(
            fixedDelayString = "${notify.status.reap-interval-ms:60000}",
            scheduler = StatusReaperConfig.STATUS_SCHEDULER_BEAN)
    public void reapLocalStatuses() {
        int expiredAccepted = runIsolated("10 过期作废", this::reapExpiredAccepted);
        int handledAccepted = runIsolated("10 滞留处理", this::requeueStaleAccepted);
        int handledSending = runIsolated("15 超时处理", this::handleStaleSending);
        int handledEmailUnknown = runIsolated("45 邮件兜底", this::requeueEmailUnknown);
        int retriedFailed = runIsolated("40 阶梯自动重投", this::requeueFailedAutoRetryable);

        if (expiredAccepted > 0 || handledAccepted > 0 || handledSending > 0
                || handledEmailUnknown > 0 || retriedFailed > 0) {
            log.info("本地扫尾完成：10过期作废={}，10滞留={}，15超时={}，45邮件兜底={}，40自动重投={}",
                    expiredAccepted, handledAccepted, handledSending, handledEmailUnknown, retriedFailed);
        }
    }

    /**
     * 清理已超过有效发送截止时间的 {@code 10 已受理} 记录：直接作废落 {@code 40 + 4012}，绝不补发。
     */
    public int reapExpiredAccepted() {
        List<MsgRecord> expired = msgRecordMapper.selectExpiredAccepted(effectiveBatchSize());
        int count = 0;
        for (MsgRecord record : expired) {
            if (compensationPolicy.dropToFailed(record, MsgStatus.ACCEPTED,
                    ErrorCode.MESSAGE_EXPIRED.getCode(), MessageDispatchExecutor.EXPIRED_FAIL_REASON)) {
                count++;
            }
        }
        return count;
    }

    /**
     * 处理滞留超时的 {@code 10 已受理} 记录（高优直接落 {@code 40 (5000)}，低优/邮件经统一护栏重投）。
     */
    public int requeueStaleAccepted() {
        List<MsgRecord> stale = msgRecordMapper.selectStaleAccepted(
                properties.getAcceptedTimeoutSeconds(), effectiveBatchSize());
        if (stale.isEmpty()) {
            return 0;
        }
        LocalDateTime dbNow = compensationPolicy.currentDbNow();
        int handled = 0;
        for (MsgRecord record : stale) {
            if (compensationPolicy.requeueOrTerminate(record, MsgStatus.ACCEPTED,
                    ErrorCode.SYSTEM_ERROR.getCode(),
                    CompensationPolicy.HIGH_PRIORITY_STALE_DROP_REASON, dbNow)) {
                handled++;
            }
        }
        return handled;
    }

    /**
     * 处理滞留超时的 {@code 15 发送中} 记录：
     * <ul>
     *   <li>邮件（无异步回执/查单接口）：走统一护栏（含撤回/过期/上限校验）直接退回 {@code 10} 重投或落 {@code 40}；</li>
     *   <li>短信（高优/低优）或缺失路由：转 {@code 45 (5003)} 并设 {@code next_query_time = NOW()}，
     *       避免重复等待，交由 {@link DeliveryReconciler} 立刻发起首次主动查单。</li>
     * </ul>
     */
    public int handleStaleSending() {
        List<MsgRecord> stuck = msgRecordMapper.selectStaleSending(
                properties.getSendingTimeoutSeconds(), effectiveBatchSize());
        if (stuck.isEmpty()) {
            return 0;
        }
        LocalDateTime dbNow = compensationPolicy.currentDbNow();
        int handled = 0;
        for (MsgRecord record : stuck) {
            CompensationPolicy.RouteInfo route = compensationPolicy.resolveRoute(record);
            if (route != null && EmailChannelSender.CHANNEL_EMAIL.equals(route.channelType())) {
                if (compensationPolicy.requeueOrTerminate(record, MsgStatus.SENDING,
                        ErrorCode.SYSTEM_ERROR.getCode(),
                        CompensationPolicy.AUTO_RETRY_EXHAUSTED_REASON, dbNow)) {
                    handled++;
                }
                continue;
            }

            boolean highPriority = route != null
                    && StatusReaperProperties.isHighPrioritySms(route.channelType(), route.priority());
            String reason = highPriority
                    ? HIGH_PRIORITY_SENDING_INTERRUPTED_REASON
                    : LOW_PRIORITY_SENDING_INTERRUPTED_REASON;
            int affected = msgRecordMapper.markSendingAsUnknownForReconcile(
                    record.getId(), ErrorCode.VENDOR_TIMEOUT.getCode(), reason);
            if (affected > 0) {
                handled++;
                log.error("[ALERT] 15 发送中长时间未回写，已转 45 (5003) 并排入立即对账: messageId={}, highPriority={}",
                        record.getMessageId(), highPriority);
            }
        }
        return handled;
    }

    /**
     * 兜底处理极端情况下落入 {@code 45 结果未知} 的邮件记录（邮件无查单接口，直接走统一补偿护栏）。
     */
    public int requeueEmailUnknown() {
        List<MsgRecord> emailUnknown = msgRecordMapper.selectEmailUnknownForCompensation(
                properties.getUnknownInitialQueryDelaySeconds(), effectiveBatchSize());
        if (emailUnknown.isEmpty()) {
            return 0;
        }
        LocalDateTime dbNow = compensationPolicy.currentDbNow();
        int handled = 0;
        for (MsgRecord record : emailUnknown) {
            if (compensationPolicy.requeueOrTerminate(record, MsgStatus.UNKNOWN,
                    ErrorCode.VENDOR_TIMEOUT.getCode(),
                    CompensationPolicy.AUTO_RETRY_EXHAUSTED_REASON, dbNow)) {
                handled++;
            }
        }
        return handled;
    }

    /**
     * 扫描到达阶梯重投时间的 {@code 40} 可重试失败记录（仅限低优短信与邮件，错误码 {@code 5000/5001/5002}），
     * 经统一护栏退回 {@code 10} 并重新投递 MQ。
     */
    public int requeueFailedAutoRetryable() {
        List<MsgRecord> due = msgRecordMapper.selectFailedDueForAutoRetry(effectiveBatchSize());
        if (due.isEmpty()) {
            return 0;
        }
        LocalDateTime dbNow = compensationPolicy.currentDbNow();
        int handled = 0;
        for (MsgRecord record : due) {
            if (compensationPolicy.requeueOrTerminate(record, MsgStatus.FAILED,
                    ErrorCode.SYSTEM_ERROR.getCode(),
                    CompensationPolicy.AUTO_RETRY_EXHAUSTED_REASON, dbNow)) {
                handled++;
            }
        }
        return handled;
    }

    private int effectiveBatchSize() {
        return Math.max(1, properties.getBatchSize());
    }

    private int runIsolated(String stageName, IntSupplier action) {
        try {
            return action.getAsInt();
        } catch (RuntimeException ex) {
            log.error("[ALERT] 本地扫尾阶段执行异常（已隔离，不影响后续阶段）: stage={}, error={}",
                    stageName, ex.getMessage(), ex);
            return 0;
        }
    }
}
