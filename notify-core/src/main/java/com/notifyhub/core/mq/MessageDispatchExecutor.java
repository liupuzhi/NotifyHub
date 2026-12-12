package com.notifyhub.core.mq;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.channel.ChannelRouter;
import com.notifyhub.core.channel.ChannelSendResult;
import com.notifyhub.core.channel.ChannelSender;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.LogBusProperties;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 消息投递执行器：同步完成真实外发并回写流水状态。
 *
 * <p>幂等性靠「状态抢占」实现：外发前用条件更新把流水从 {@code 10 已受理} 改为
 * {@code 15 发送中}，只有更新影响行数为 1 的一方才有权调用供应商。同一消息被
 * 重复投递时，后到者因状态已不是 10 而影响行数为 0，直接放弃，从而避免重复发送。</p>
 *
 * <p>外发失败时按错误码决定处置：可重试的把状态回退到 10 后抛出异常交由消费者重投；
 * 「结果未知」的直接落 {@code 45}，最终状态由供应商回执确认。</p>
 */
@Slf4j
@Component
public class MessageDispatchExecutor {

    private static final String DEFAULT_SEND_FAIL_REASON = "外部通道发送失败";
    public static final String EXPIRED_FAIL_REASON = "消息超过有效发送时间，已作废不再补发";

    private final ChannelRouter channelRouter;
    private final MsgRecordMapper msgRecordMapper;
    private final StatusReaperProperties statusProperties;
    private final LogBusProperties logBusProperties;
    private final RedisDispatchClaimGuard dispatchClaimGuard;
    private final MsgLogEventPublisher msgLogEventPublisher;

    public MessageDispatchExecutor(ChannelRouter channelRouter, MsgRecordMapper msgRecordMapper) {
        this(channelRouter, msgRecordMapper, new StatusReaperProperties(), new LogBusProperties(), null, null);
    }

    public MessageDispatchExecutor(ChannelRouter channelRouter,
                                   MsgRecordMapper msgRecordMapper,
                                   StatusReaperProperties statusProperties) {
        this(channelRouter, msgRecordMapper, statusProperties, new LogBusProperties(), null, null);
    }

    @Autowired
    public MessageDispatchExecutor(ChannelRouter channelRouter,
                                   MsgRecordMapper msgRecordMapper,
                                   StatusReaperProperties statusProperties,
                                   LogBusProperties logBusProperties,
                                   RedisDispatchClaimGuard dispatchClaimGuard,
                                   MsgLogEventPublisher msgLogEventPublisher) {
        this.channelRouter = channelRouter;
        this.msgRecordMapper = msgRecordMapper;
        this.statusProperties = statusProperties;
        this.logBusProperties = logBusProperties;
        this.dispatchClaimGuard = dispatchClaimGuard;
        this.msgLogEventPublisher = msgLogEventPublisher;
    }

    /**
     * 抢占发送权并外发（默认可重试失败释放发送权）。
     */
    public boolean sendAndUpdate(MessageDispatchTask task) {
        return sendAndUpdate(task, true);
    }

    /**
     * 抢占发送权并外发。
     *
     * @param releaseOnRetryableFailure 可重试失败时是否把 {@code 15} 退回 {@code 10}；
     *                                  末次重试传 {@code false}，让外层直接一步由 {@code 15 → 40} 收敛，
     *                                  避免两步撕裂导致记录卡死在 {@code 10} 或突破最大重试上限
     * @return {@code true} 表示真正执行了外发（无论成功或失败），
     *         {@code false} 表示未抢到发送权或消息已过期作废，消息应视作已处理并直接确认
     * @throws RuntimeException 仅在「确定未送达」或「结果未知」时抛出，交由消费桥接器处置
     */
    public boolean sendAndUpdate(MessageDispatchTask task, boolean releaseOnRetryableFailure) {
        String messageId = task.getMessageId();

        if (task.isExpired(System.currentTimeMillis())) {
            markExpiredIfAccepted(messageId);
            return false;
        }

        if (!tryClaim(messageId)) {
            log.info("未抢到发送权，判定为重复投递并丢弃: messageId={}", messageId);
            return false;
        }

        ChannelSendResult result;
        try {
            ChannelSender sender = channelRouter.route(task.getChannelType());
            result = sender.send(task);
        } catch (RuntimeException ex) {
            if (isRetryable(ex) && releaseOnRetryableFailure) {
                releaseClaim(messageId);
            }
            throw ex;
        }

        // 供应商已受理，消息已发出：此后任何异常都不能再触发重投，否则会重复发送
        try {
            markSendSucceeded(messageId, result);
        } catch (RuntimeException ex) {
            log.error("[ALERT] 外发成功但回写失败，不再重投，状态保持 15 由兜底任务转结果未知: "
                            + "messageId={}, vendorCode={}, vendorMsgId={}, error={}",
                    messageId, result.vendorCode(), result.vendorMsgId(), ex.getMessage(), ex);
        }
        return true;
    }

    /**
     * 消息在消费外发前已超过有效截止时间（如验证码积压超时），仅在未被处理时直接作废。
     */
    void markExpiredIfAccepted(String messageId) {
        if (isLogBusEnabled()) {
            if (dispatchClaimGuard.tryClaim(messageId)) {
                log.error("[ALERT] 消息超过有效发送时间，消费端直接作废不再外发: messageId={}", messageId);
                msgLogEventPublisher.publishQuietly(MsgLogEvent.failed(
                        messageId, null, null,
                        ErrorCode.MESSAGE_EXPIRED.getCode(), EXPIRED_FAIL_REASON, false));
            } else {
                log.info("消息已过期且状态已推进，跳过重复投递: messageId={}", messageId);
            }
            return;
        }
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .eq(MsgRecord::getStatus, MsgStatus.ACCEPTED)
                .set(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getErrorCode, ErrorCode.MESSAGE_EXPIRED.getCode())
                .set(MsgRecord::getFailReason, EXPIRED_FAIL_REASON));
        if (affected > 0) {
            log.error("[ALERT] 消息超过有效发送时间，消费端直接作废不再外发: messageId={}", messageId);
        } else {
            log.info("消息已过期且状态已推进，跳过重复投递: messageId={}", messageId);
        }
    }

    /**
     * 抢占发送权：V5 日志总线模式走 Redis {@code SETNX}，V4 模式走数据库 {@code 10 → 15} 行锁条件更新。
     */
    boolean tryClaim(String messageId) {
        if (isLogBusEnabled()) {
            return dispatchClaimGuard.tryClaim(messageId);
        }
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .eq(MsgRecord::getStatus, MsgStatus.ACCEPTED)
                .set(MsgRecord::getStatus, MsgStatus.SENDING));
        return affected > 0;
    }

    /**
     * 释放发送权：V5 日志总线模式删除 Redis 抢占键，V4 模式将 {@code 15} 退回 {@code 10}。
     */
    void releaseClaim(String messageId) {
        if (isLogBusEnabled()) {
            dispatchClaimGuard.release(messageId);
            return;
        }
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .eq(MsgRecord::getStatus, MsgStatus.SENDING)
                .set(MsgRecord::getStatus, MsgStatus.ACCEPTED));
        if (affected == 0) {
            log.warn("释放发送权未生效，状态可能已被其它流程推进: messageId={}", messageId);
        }
    }

    /**
     * 判断异常是否允许自动重投。
     *
     * <p>只有「确定未送达」的情况可以重试：供应商明确拒绝（HTTP 4xx/5xx）、
     * 连接未建立、以及非渠道层的其它异常。读取超时属于「结果未知」，重试会导致重复发送。</p>
     */
    public static boolean isRetryable(Throwable ex) {
        if (ex instanceof BizException bizException) {
            return bizException.getCode() != ErrorCode.VENDOR_TIMEOUT.getCode();
        }
        return true;
    }

    /**
     * 落库「结果未知」（调用超时）：写入 {@code 5003} 错误码并排入首次主动查单时间，
     * 等待供应商异步回执或对账线程主动反查确认。
     */
    public void markUnknown(String messageId, String reason) {
        markUnknown(messageId, null, reason);
    }

    /**
     * 落库「结果未知」（调用超时）并记录实际触发超时的供应商编码，确保切流到 {@code VENDOR_B} 后
     * 若备通道读超时，主动对账线程也能精确反查 {@code VENDOR_B} 而非误查 {@code VENDOR_A}。
     */
    public void markUnknown(String messageId, String vendorCode, String reason) {
        String normalizedReason = FailReasonHelper.normalize(reason, "外部通道响应超时，结果未知");
        long initialDelay = Math.max(0L, statusProperties.getUnknownInitialQueryDelaySeconds());
        if (isLogBusEnabled()) {
            msgLogEventPublisher.publishQuietly(MsgLogEvent.unknown(
                    messageId, vendorCode, ErrorCode.VENDOR_TIMEOUT.getCode(), normalizedReason, initialDelay));
            return;
        }
        int affected = msgRecordMapper.markUnknownWithQueryDelay(
                messageId, vendorCode, ErrorCode.VENDOR_TIMEOUT.getCode(), normalizedReason, initialDelay);
        if (affected == 0) {
            log.warn("回写消息结果未知状态未生效: messageId={}, vendorCode={}", messageId, vendorCode);
        }
    }

    /**
     * 落库终态失败（重试耗尽时由消费者调用）：
     * <ul>
     *   <li>高优短信（验证码等）：直接丢弃，{@code next_retry_time=NULL}；</li>
     *   <li>低优短信与邮件：按阶梯退避写入 {@code next_retry_time}，由后台自动延迟重投。</li>
     * </ul>
     */
    public void markFailed(MessageDispatchTask task, String reason, int errorCode) {
        boolean scheduleAutoRetry = task != null
                && StatusReaperProperties.isAutoRetryEligible(task.getChannelType(), task.getPriority());
        markFailedInternal(task != null ? task.getMessageId() : null, reason, errorCode, scheduleAutoRetry);
    }

    /**
     * 兼容旧签名的终态失败落库（默认不安排后台自动重投）。
     */
    public void markFailed(String messageId, String reason, int errorCode) {
        markFailedInternal(messageId, reason, errorCode, false);
    }

    private void markFailedInternal(String messageId, String reason, int errorCode, boolean scheduleAutoRetry) {
        String normalizedReason = FailReasonHelper.normalize(reason, DEFAULT_SEND_FAIL_REASON);
        if (isLogBusEnabled()) {
            msgLogEventPublisher.publishQuietly(MsgLogEvent.failed(
                    messageId, null, null, errorCode, normalizedReason, scheduleAutoRetry));
            return;
        }
        int affected = msgRecordMapper.markFailedWithRetrySchedule(
                messageId,
                normalizedReason,
                errorCode,
                scheduleAutoRetry ? 1 : 0,
                statusProperties.getMaxAutoRequeueCount(),
                statusProperties.resolveAutoRetryBackoffSeconds(0),
                statusProperties.resolveAutoRetryBackoffSeconds(1),
                statusProperties.resolveAutoRetryBackoffSeconds(2));
        if (affected == 0) {
            log.warn("回写消息失败状态未生效: messageId={}, errorCode={}, scheduleAutoRetry={}",
                    messageId, errorCode, scheduleAutoRetry);
        }
    }

    private void markSendSucceeded(String messageId, ChannelSendResult result) {
        if (isLogBusEnabled()) {
            if (!result.deliveredImmediately()) {
                sleepForOutOfOrderDrill(messageId);
            }
            MsgLogEvent event = result.deliveredImmediately()
                    ? MsgLogEvent.delivered(messageId, result.vendorCode(), result.vendorMsgId())
                    : MsgLogEvent.vendorAccepted(messageId, result.vendorCode(), result.vendorMsgId());
            msgLogEventPublisher.publishQuietly(event);
            return;
        }
        int targetStatus = result.deliveredImmediately() ? MsgStatus.DELIVERED : MsgStatus.VENDOR_ACCEPTED;
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .eq(MsgRecord::getStatus, MsgStatus.SENDING)
                .set(MsgRecord::getVendorCode, result.vendorCode())
                .set(MsgRecord::getVendorMsgId, result.vendorMsgId())
                .set(MsgRecord::getStatus, targetStatus));
        if (affected == 0) {
            log.warn("回写外发成功状态未生效，状态可能已被其它流程推进: messageId={}, targetStatus={}",
                    messageId, targetStatus);
        }
    }

    private void sleepForOutOfOrderDrill(String messageId) {
        long delayMs = logBusProperties.getVendorAcceptedEventDelayMs();
        if (delayMs <= 0L) {
            return;
        }
        try {
            log.info("乱序演练延迟上报 20 通道已受理事件: messageId={}, delayMs={}", messageId, delayMs);
            Thread.sleep(delayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("乱序演练延迟等待被中断，立即上报 20 事件: messageId={}", messageId);
        }
    }

    private boolean isLogBusEnabled() {
        return logBusProperties != null && logBusProperties.isEnabled();
    }
}
