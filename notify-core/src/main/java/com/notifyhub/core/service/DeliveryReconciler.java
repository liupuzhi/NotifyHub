package com.notifyhub.core.service;

import com.notifyhub.core.channel.EmailChannelSender;
import com.notifyhub.core.client.VendorClient;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.StatusReaperConfig;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.dto.VendorDeliveryQueryResp;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.mq.MessageDispatchExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * 外部短信供应商主动对账任务（Push + Pull 闭环），运行在独立调度线程上，与本地扫尾完全隔离。
 *
 * <p>统一接管 {@code 20 通道已受理} 与 {@code 45 结果未知} 的主动查单与阶梯退避：</p>
 * <ul>
 *   <li>{@code DELIVERED} → 经 {@link CallbackService} 收敛为 {@code 30}；</li>
 *   <li>{@code FAILED} → 经 {@link CallbackService} 收敛为 {@code 40}；</li>
 *   <li>{@code PENDING} → {@code 45} 晋升为 {@code 20} 并补填外部流水号，与 {@code 20} 共用 {@code query_count} 阶梯退避，超限落 {@code 40 (5003)}；</li>
 *   <li>查单网络异常（返回 {@code null}）→ {@code 20} 与 {@code 45} 均按 {@code query_count} 阶梯退避重查，不因瞬时抖动误杀或盲重发；
 *       达上限后保守落 {@code 40 (5003)}，且单轮连续失败达到阈值立即熔断短路保护线程；</li>
 *   <li>{@code NOT_FOUND} → 供应商明确查无受理记录，统一交由 {@link CompensationPolicy}（高优落 {@code 40}，低优满足护栏退 {@code 10} 重投并清空历史查单/流水字段）。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DeliveryReconciler {

    static final String VENDOR_QUERY_EXHAUSTED_REASON = "通道受理后多次主动反查仍未确认终态，已保守终止追踪";
    static final String UNKNOWN_QUERY_EXHAUSTED_REASON = "结果未知状态多次主动反查仍未确认终态，已保守终止";
    static final String UNKNOWN_PUSH_TIMEOUT_FAIL_REASON = "超时未收到供应商回执且未开启主动查单，已保守终止";

    private final MsgRecordMapper msgRecordMapper;
    private final StatusReaperProperties properties;
    private final VendorClient vendorClient;
    private final CallbackService callbackService;
    private final CompensationPolicy compensationPolicy;

    /**
     * 周期性执行外部短信主动对账（20 + 45 共用单轮连续失败短路保护）。
     */
    @Scheduled(
            fixedDelayString = "${notify.status.reconcile-interval-ms:60000}",
            scheduler = StatusReaperConfig.STATUS_SCHEDULER_BEAN)
    public void reconcileAll() {
        ConsecutiveFailureTracker tracker = new ConsecutiveFailureTracker(properties.getMaxConsecutiveQueryFailures());
        int reconciledVendor = runIsolated("20 主动反查", () -> reconcileVendorAccepted(tracker));
        int reconciledUnknown = runIsolated("45 主动反查与收口", () -> reconcileUnknown(tracker));

        if (reconciledVendor > 0 || reconciledUnknown > 0) {
            log.info("外部对账完成：20反查={}，45反查/收口={}，触发连续失败短路={}",
                    reconciledVendor, reconciledUnknown, tracker.isTripped());
        }
    }

    /**
     * 对超期或到点的 {@code 20 通道已受理} 短信记录发起主动查单对账。
     */
    public int reconcileVendorAccepted() {
        return reconcileVendorAccepted(new ConsecutiveFailureTracker(properties.getMaxConsecutiveQueryFailures()));
    }

    /**
     * 对到点的 {@code 45 结果未知} 短信记录发起主动查单对账（关闭主动查单时执行纯 Push 超时保守收口）。
     */
    public int reconcileUnknown() {
        return reconcileUnknown(new ConsecutiveFailureTracker(properties.getMaxConsecutiveQueryFailures()));
    }

    /**
     * 面向管理端单条流水触发一次主动对账：严格校验仅允许 {@code 20} 或 {@code 45} 状态的 SMS 流水，
     * 并复用与后台定时任务完全一致的 CAS 条件更新，绝不破坏单向状态机。
     */
    public SingleReconcileOutcome reconcileSingle(String messageId) {
        String normalized = StringUtils.hasText(messageId) ? messageId.trim() : null;
        if (normalized == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "messageId不能为空");
        }
        MsgRecord record = msgRecordMapper.selectByMessageId(normalized);
        if (record == null) {
            throw new BizException(ErrorCode.MESSAGE_NOT_FOUND);
        }
        int previousStatus = record.getStatus() == null ? -1 : record.getStatus();
        if (previousStatus != MsgStatus.VENDOR_ACCEPTED && previousStatus != MsgStatus.UNKNOWN) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "仅状态为 20(通道已受理) 或 45(结果未知) 的短信流水支持立即查单对账，当前状态: " + previousStatus);
        }
        if (isResolvedAsEmail(record)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "邮件渠道不支持外部短信供应商主动查单对账");
        }

        LocalDateTime dbNow = compensationPolicy.currentDbNow();
        VendorDeliveryQueryResp resp =
                vendorClient.queryDeliveryStatus(record.getVendorCode(), record.getMessageId());

        boolean updated;
        String vendorStatus;
        if (resp == null) {
            vendorStatus = "UNAVAILABLE";
            updated = handlePendingOrUnavailable(record, previousStatus, null, "管理端手动查单请求失败");
        } else {
            vendorStatus = resp.getDeliveryStatus();
            updated = applyQueryResponse(record, previousStatus, resp, dbNow);
        }

        MsgRecord latest = msgRecordMapper.selectByMessageId(normalized);
        int currentStatus = latest != null && latest.getStatus() != null ? latest.getStatus() : previousStatus;
        return new SingleReconcileOutcome(previousStatus, currentStatus, vendorStatus, updated, latest);
    }

    public record SingleReconcileOutcome(
            int previousStatus,
            int currentStatus,
            String vendorQueryStatus,
            boolean updated,
            MsgRecord record) {
    }

    private int reconcileVendorAccepted(ConsecutiveFailureTracker tracker) {
        if (!properties.isVendorQueryEnabled() || tracker.isTripped()) {
            return 0;
        }
        List<MsgRecord> pending = msgRecordMapper.selectVendorAcceptedForReconcile(
                properties.getVendorAcceptedTimeoutSeconds(), effectiveBatchSize());
        return reconcileBatch(pending, MsgStatus.VENDOR_ACCEPTED, tracker);
    }

    private int reconcileUnknown(ConsecutiveFailureTracker tracker) {
        if (!properties.isVendorQueryEnabled()) {
            return reconcileUnknownPushFallback();
        }
        if (tracker.isTripped()) {
            return 0;
        }
        List<MsgRecord> unknown = msgRecordMapper.selectUnknownForReconcile(
                properties.getUnknownInitialQueryDelaySeconds(), effectiveBatchSize());
        return reconcileBatch(unknown, MsgStatus.UNKNOWN, tracker);
    }

    private int reconcileBatch(List<MsgRecord> records, int expectedStatus, ConsecutiveFailureTracker tracker) {
        if (records.isEmpty()) {
            return 0;
        }
        LocalDateTime dbNow = compensationPolicy.currentDbNow();
        int handled = 0;
        for (MsgRecord record : records) {
            if (tracker.isTripped()) {
                break;
            }
            if (expectedStatus == MsgStatus.UNKNOWN && isResolvedAsEmail(record)) {
                if (compensationPolicy.requeueOrTerminate(record, MsgStatus.UNKNOWN,
                        ErrorCode.VENDOR_TIMEOUT.getCode(), UNKNOWN_QUERY_EXHAUSTED_REASON, dbNow)) {
                    handled++;
                }
                continue;
            }

            VendorDeliveryQueryResp resp =
                    vendorClient.queryDeliveryStatus(record.getVendorCode(), record.getMessageId());
            if (resp == null) {
                if (handlePendingOrUnavailable(record, expectedStatus, null, "查单请求失败")) {
                    handled++;
                }
                tracker.recordFailure(record.getMessageId(), expectedStatus);
                continue;
            }

            tracker.recordSuccess();
            if (applyQueryResponse(record, expectedStatus, resp, dbNow)) {
                handled++;
            }
        }
        return handled;
    }

    private boolean applyQueryResponse(MsgRecord record,
                                       int expectedStatus,
                                       VendorDeliveryQueryResp resp,
                                       LocalDateTime dbNow) {
        String status = resp.getDeliveryStatus();
        if (VendorDeliveryQueryResp.STATUS_DELIVERED.equalsIgnoreCase(status)) {
            boolean updated = callbackService.applyDeliveryResult(
                    record, resp.getVendorCode(), resp.getVendorMsgId(), true, null);
            if (updated) {
                log.info("{} 主动反查确认已送达，收敛为 30: messageId={}, vendorMsgId={}",
                        expectedStatus, record.getMessageId(), resp.getVendorMsgId());
            }
            return updated;
        }
        if (VendorDeliveryQueryResp.STATUS_FAILED.equalsIgnoreCase(status)) {
            boolean updated = callbackService.applyDeliveryResult(
                    record, resp.getVendorCode(), resp.getVendorMsgId(), false, resp.getFailReason());
            if (updated) {
                log.info("{} 主动反查确认投递失败，收敛为 40: messageId={}, reason={}",
                        expectedStatus, record.getMessageId(), resp.getFailReason());
            }
            return updated;
        }
        if (VendorDeliveryQueryResp.STATUS_NOT_FOUND.equalsIgnoreCase(status)) {
            return compensationPolicy.requeueOrTerminate(record, expectedStatus,
                    ErrorCode.SYSTEM_ERROR.getCode(),
                    CompensationPolicy.VENDOR_RECORD_NOT_FOUND_REASON, dbNow);
        }
        return handlePendingOrUnavailable(record, expectedStatus, resp, "供应商仍处于 PENDING");
    }

    private boolean handlePendingOrUnavailable(MsgRecord record,
                                               int expectedStatus,
                                               VendorDeliveryQueryResp resp,
                                               String detail) {
        int currentAttempts = safeCount(record.getQueryCount());
        int nextAttempt = currentAttempts + 1;
        String vendorCode = resp != null ? resp.getVendorCode() : null;
        String vendorMsgId = resp != null ? resp.getVendorMsgId() : null;

        if (nextAttempt >= properties.getMaxVendorQueryAttempts()) {
            String failReason = expectedStatus == MsgStatus.VENDOR_ACCEPTED
                    ? VENDOR_QUERY_EXHAUSTED_REASON
                    : UNKNOWN_QUERY_EXHAUSTED_REASON;
            int affected = msgRecordMapper.terminateQueryExhausted(
                    record.getId(),
                    expectedStatus,
                    currentAttempts,
                    vendorCode,
                    vendorMsgId,
                    ErrorCode.VENDOR_TIMEOUT.getCode(),
                    failReason);
            if (affected > 0) {
                log.error("[ALERT] {} 主动反查达到上限仍未收敛，已保守终止落 40 (5003): messageId={}, attempts={}, detail={}",
                        expectedStatus, record.getMessageId(), nextAttempt, detail);
                return true;
            }
            return false;
        }

        long delaySeconds = properties.resolveNextQueryBackoffSeconds(nextAttempt);
        if (expectedStatus == MsgStatus.UNKNOWN
                && resp != null
                && VendorDeliveryQueryResp.STATUS_PENDING.equalsIgnoreCase(resp.getDeliveryStatus())) {
            int affected = msgRecordMapper.promoteUnknownToVendorAccepted(
                    record.getId(), currentAttempts, vendorCode, vendorMsgId, delaySeconds);
            if (affected > 0) {
                log.info("45 主动反查确认供应商已受理，晋升为 20 并按退避跟踪: messageId={}, vendorMsgId={}, attempt={}, nextDelaySec={}",
                        record.getMessageId(), vendorMsgId, nextAttempt, delaySeconds);
                return true;
            }
            return false;
        }

        int affected = msgRecordMapper.scheduleNextQuery(
                record.getId(), expectedStatus, currentAttempts, delaySeconds);
        if (affected > 0) {
            log.info("{} 主动反查暂未收敛，按阶梯退避延后重查: messageId={}, attempt={}, nextDelaySec={}, detail={}",
                    expectedStatus, record.getMessageId(), nextAttempt, delaySeconds, detail);
            return true;
        }
        return false;
    }

    /**
     * 关闭主动查单（纯 Push 模式）时对超时 {@code 45} 执行保守收口：
     * 邮件走统一补投护栏，短信（无论高低优）一律保守落 {@code 40 (5003/4012)}，避免重复发送。
     */
    private int reconcileUnknownPushFallback() {
        List<MsgRecord> expired = msgRecordMapper.selectUnknownForPushFallback(
                properties.getUnknownFallbackTimeoutSeconds(), effectiveBatchSize());
        if (expired.isEmpty()) {
            return 0;
        }
        LocalDateTime dbNow = compensationPolicy.currentDbNow();
        int handled = 0;
        for (MsgRecord record : expired) {
            if (isResolvedAsEmail(record)) {
                if (compensationPolicy.requeueOrTerminate(record, MsgStatus.UNKNOWN,
                        ErrorCode.VENDOR_TIMEOUT.getCode(), UNKNOWN_PUSH_TIMEOUT_FAIL_REASON, dbNow)) {
                    handled++;
                }
                continue;
            }
            boolean isExpired = compensationPolicy.isExpired(record, dbNow);
            int errorCode = isExpired ? ErrorCode.MESSAGE_EXPIRED.getCode() : ErrorCode.VENDOR_TIMEOUT.getCode();
            String reason = isExpired ? MessageDispatchExecutor.EXPIRED_FAIL_REASON : UNKNOWN_PUSH_TIMEOUT_FAIL_REASON;
            if (compensationPolicy.dropToFailed(record, MsgStatus.UNKNOWN, errorCode, reason)) {
                handled++;
            }
        }
        return handled;
    }

    private boolean isResolvedAsEmail(MsgRecord record) {
        CompensationPolicy.RouteInfo route = compensationPolicy.resolveRoute(record);
        return route != null && EmailChannelSender.CHANNEL_EMAIL.equals(route.channelType());
    }

    private int safeCount(Integer value) {
        return value == null ? 0 : value;
    }

    private int effectiveBatchSize() {
        return Math.max(1, properties.getBatchSize());
    }

    private int runIsolated(String stageName, IntSupplier action) {
        try {
            return action.getAsInt();
        } catch (RuntimeException ex) {
            log.error("[ALERT] 外部对账阶段执行异常（已隔离，不影响后续阶段）: stage={}, error={}",
                    stageName, ex.getMessage(), ex);
            return 0;
        }
    }

    private static final class ConsecutiveFailureTracker {
        private final int threshold;
        private int consecutiveFailures;
        private boolean tripped;

        private ConsecutiveFailureTracker(int threshold) {
            this.threshold = threshold;
        }

        private void recordSuccess() {
            this.consecutiveFailures = 0;
        }

        private void recordFailure(String messageId, int expectedStatus) {
            if (threshold <= 0) {
                return;
            }
            consecutiveFailures++;
            if (consecutiveFailures >= threshold && !tripped) {
                tripped = true;
                log.error("[ALERT] 供应商查单连续失败达到阈值，提前熔断本轮剩余对账以保护调度线程: "
                        + "consecutiveFailures={}, lastStatus={}, lastMessageId={}",
                        consecutiveFailures, expectedStatus, messageId);
            }
        }

        private boolean isTripped() {
            return tripped;
        }
    }
}
