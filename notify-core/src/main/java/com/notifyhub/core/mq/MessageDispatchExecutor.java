package com.notifyhub.core.mq;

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
 * <p>由 MQ 消费线程直接调用。外发失败时按错误码决定处置方式：
 * 「确定未送达」抛出异常交由消费者重投；「结果未知」直接落 {@code status=45} 并 ACK，
 * 避免重复发送，最终状态由供应商回执确认。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MessageDispatchExecutor {

    private static final String DEFAULT_SEND_FAIL_REASON = "外部通道发送失败";

    private final ChannelRouter channelRouter;
    private final MsgRecordMapper msgRecordMapper;

    /**
     * 路由到对应渠道策略外发，成功则把流水推进到 20 通道已受理。
     *
     * @throws RuntimeException 仅在「确定未送达」时抛出，交由消费者重投
     */
    public void sendAndUpdate(MessageDispatchTask task) {
        ChannelSender sender = channelRouter.route(task.getChannelType());
        ChannelSendResult result = sender.send(task);
        markVendorAccepted(task.getMessageId(), result);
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
                FailReasonHelper.normalize(reason, "外部通道响应超时，结果未知"));
    }

    /**
     * 落库终态失败（重试耗尽时由消费者调用）。
     */
    public void markFailed(String messageId, String reason) {
        updateStatus(messageId, MsgStatus.FAILED,
                FailReasonHelper.normalize(reason, DEFAULT_SEND_FAIL_REASON));
    }

    private void markVendorAccepted(String messageId, ChannelSendResult result) {
        try {
            msgRecordMapper.updateById(MsgRecord.builder()
                    .id(loadRecordId(messageId))
                    .vendorCode(result.vendorCode())
                    .vendorMsgId(result.vendorMsgId())
                    .status(MsgStatus.VENDOR_ACCEPTED)
                    .build());
        } catch (RuntimeException ex) {
            log.error("回写通道已受理状态失败: messageId={}", messageId, ex);
        }
    }

    private void updateStatus(String messageId, int status, String failReason) {
        try {
            msgRecordMapper.updateById(MsgRecord.builder()
                    .id(loadRecordId(messageId))
                    .status(status)
                    .failReason(failReason)
                    .build());
        } catch (RuntimeException ex) {
            log.error("回写消息状态失败: messageId={}, status={}", messageId, status, ex);
        }
    }

    private Long loadRecordId(String messageId) {
        MsgRecord record = msgRecordMapper.selectByMessageId(messageId);
        if (record == null) {
            throw new IllegalStateException("消息流水不存在: " + messageId);
        }
        return record.getId();
    }
}
