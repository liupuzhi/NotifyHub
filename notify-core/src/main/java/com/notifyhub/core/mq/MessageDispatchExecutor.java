package com.notifyhub.core.mq;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.channel.ChannelRouter;
import com.notifyhub.core.channel.ChannelSendResult;
import com.notifyhub.core.channel.ChannelSender;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.common.MsgStatus;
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

    public MessageDispatchExecutor(ChannelRouter channelRouter, MsgRecordMapper msgRecordMapper) {
        this(channelRouter, msgRecordMapper, new StatusReaperProperties());
    }

    @Autowired
    public MessageDispatchExecutor(ChannelRouter channelRouter,
                                   MsgRecordMapper msgRecordMapper,
                                   StatusReaperProperties statusProperties) {
        this.channelRouter = channelRouter;
        this.msgRecordMapper = msgRecordMapper;
        this.statusProperties = statusProperties;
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
     * 消息在消费外发前已超过有效截止时间（如验证码积压超时），仅在仍处于 {@code 10 已受理} 时直接作废。
     */
    void markExpiredIfAccepted(String messageId) {
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .eq(MsgRecord::getStatus, MsgStatus.ACCEPTED)
                .set(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getErrorCode, ErrorCode.MESSAGE_EXPIRED.getCode())
                .set(MsgRecord::getFailReason, EXPIRED_FAIL_REASON)
                .set(MsgRecord::getManualReview, 0));
        if (affected > 0) {
            log.error("[ALERT] 消息超过有效发送时间，消费端直接作废不再外发: messageId={}", messageId);
        } else {
            log.info("消息已过期且状态已推进，跳过重复投递: messageId={}", messageId);
        }
    }

    /**
     * 抢占发送权：仅当状态为 {@code 10 已受理} 时改为 {@code 15 发送中}。
     *
     * <p>条件更新由数据库行锁保证原子性，并发到达的重复消息只有一个能成功。</p>
     */
    boolean tryClaim(String messageId) {
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .eq(MsgRecord::getStatus, MsgStatus.ACCEPTED)
                .set(MsgRecord::getStatus, MsgStatus.SENDING));
        return affected > 0;
    }

    /**
     * 释放发送权：把 {@code 15 发送中} 退回 {@code 10 已受理}，让重投的消息能再次抢占。
     */
    void releaseClaim(String messageId) {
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
     * 落库「结果未知」（调用超时），等待供应商回执确认。
     */
    public void markUnknown(String messageId, String reason) {
        updateStatus(messageId, MsgStatus.UNKNOWN,
                FailReasonHelper.normalize(reason, "外部通道响应超时，结果未知"), null, false);
    }

    /**
     * 落库终态失败（重试耗尽时由消费者调用）：
     * <ul>
     *   <li>高优短信（验证码等）：直接丢弃，{@code manual_review=0}、{@code next_retry_time=NULL}；</li>
     *   <li>低优短信与邮件：按阶梯退避写入 {@code next_retry_time}，由后台自动延迟重投，{@code manual_review=0}。</li>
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
        int affected = msgRecordMapper.markFailedWithRetrySchedule(
                messageId,
                normalizedReason,
                errorCode,
                scheduleAutoRetry ? 1 : 0,
                statusProperties.getMaxAcceptedRequeueCount(),
                statusProperties.resolveAutoRetryBackoffSeconds(0),
                statusProperties.resolveAutoRetryBackoffSeconds(1),
                statusProperties.resolveAutoRetryBackoffSeconds(2));
        if (affected == 0) {
            log.warn("回写消息失败状态未生效: messageId={}, errorCode={}, scheduleAutoRetry={}",
                    messageId, errorCode, scheduleAutoRetry);
        }
    }

    private void markSendSucceeded(String messageId, ChannelSendResult result) {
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

    /**
     * 条件更新状态，避免覆盖已被其它流程推进的记录（如回执已改成 30）。
     */
    private void updateStatus(String messageId, int status, String failReason,
                              Integer errorCode, boolean manualReview) {
        LambdaUpdateWrapper<MsgRecord> update = Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .in(MsgRecord::getStatus, MsgStatus.SENDING, MsgStatus.ACCEPTED)
                .set(MsgRecord::getStatus, status)
                .set(MsgRecord::getFailReason, failReason);
        if (errorCode != null) {
            update.set(MsgRecord::getErrorCode, errorCode);
        }
        if (manualReview) {
            update.set(MsgRecord::getManualReview, 1);
        }
        int affected = msgRecordMapper.update(null, update);
        if (affected == 0) {
            log.warn("回写消息状态未生效: messageId={}, status={}", messageId, status);
        }
    }
}
