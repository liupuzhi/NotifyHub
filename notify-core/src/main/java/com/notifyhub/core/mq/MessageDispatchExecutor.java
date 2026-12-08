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
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@RequiredArgsConstructor
public class MessageDispatchExecutor {

    private static final String DEFAULT_SEND_FAIL_REASON = "外部通道发送失败";

    private static final int MANUAL_REVIEW_REQUIRED = 1;

    private final ChannelRouter channelRouter;
    private final MsgRecordMapper msgRecordMapper;

    /**
     * 抢占发送权并外发。
     *
     * @return {@code true} 表示真正执行了外发（无论成功或失败），
     *         {@code false} 表示未抢到发送权，消息应视作已处理并直接确认
     * @throws RuntimeException 仅在「确定未送达」时抛出，交由消费者重投
     */
    public boolean sendAndUpdate(MessageDispatchTask task) {
        String messageId = task.getMessageId();

        if (!tryClaim(messageId)) {
            log.info("未抢到发送权，判定为重复投递并丢弃: messageId={}", messageId);
            return false;
        }

        ChannelSendResult result;
        try {
            ChannelSender sender = channelRouter.route(task.getChannelType());
            result = sender.send(task);
        } catch (RuntimeException ex) {
            if (isRetryable(ex)) {
                releaseClaim(messageId);
            }
            throw ex;
        }

        // 供应商已受理，短信已发出：此后任何异常都不能再触发重投，否则会重复发送
        try {
            markVendorAccepted(messageId, result);
        } catch (RuntimeException ex) {
            log.error("[ALERT] 外发成功但回写失败，不再重投，状态保持 15 由兜底任务转结果未知: "
                            + "messageId={}, vendorCode={}, vendorMsgId={}, error={}",
                    messageId, result.vendorCode(), result.vendorMsgId(), ex.getMessage(), ex);
        }
        return true;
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
     * 落库终态失败并标记待人工介入（重试耗尽时由消费者调用）。
     *
     * <p>重试耗尽后消息会被确认、不再投递，因此这里保留结构化错误码并置
     * {@code manual_review=1}，供运维按 {@code manual_review=1} 检索并人工处理。</p>
     */
    public void markFailed(String messageId, String reason, int errorCode) {
        updateStatus(messageId, MsgStatus.FAILED,
                FailReasonHelper.normalize(reason, DEFAULT_SEND_FAIL_REASON), errorCode, true);
    }

    private void markVendorAccepted(String messageId, ChannelSendResult result) {
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .eq(MsgRecord::getStatus, MsgStatus.SENDING)
                .set(MsgRecord::getVendorCode, result.vendorCode())
                .set(MsgRecord::getVendorMsgId, result.vendorMsgId())
                .set(MsgRecord::getStatus, MsgStatus.VENDOR_ACCEPTED));
        if (affected == 0) {
            log.warn("回写通道已受理未生效，状态可能已被其它流程推进: messageId={}", messageId);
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
            update.set(MsgRecord::getManualReview, MANUAL_REVIEW_REQUIRED);
        }
        int affected = msgRecordMapper.update(null, update);
        if (affected == 0) {
            log.warn("回写消息状态未生效: messageId={}, status={}", messageId, status);
        }
    }
}
