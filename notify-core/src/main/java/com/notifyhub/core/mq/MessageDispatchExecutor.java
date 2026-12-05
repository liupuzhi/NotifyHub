package com.notifyhub.core.mq;

import com.notifyhub.core.channel.ChannelRouter;
import com.notifyhub.core.channel.ChannelSendResult;
import com.notifyhub.core.channel.ChannelSender;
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
 * <p>由 MQ 消费线程直接调用，方法返回即代表外发成功并已落库；
 * 抛出异常时由消费者负责重投，重试耗尽才落库终态失败。</p>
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
     * @throws RuntimeException 外发失败时抛出，交由消费者重投
     */
    public void sendAndUpdate(MessageDispatchTask task) {
        ChannelSender sender = channelRouter.route(task.getChannelType());
        ChannelSendResult result = sender.send(task);
        markVendorAccepted(task.getMessageId(), result);
    }

    /**
     * 落库终态失败（重试耗尽时由消费者调用）。
     */
    public void markFailed(String messageId, String reason) {
        try {
            msgRecordMapper.updateById(MsgRecord.builder()
                    .id(loadRecordId(messageId))
                    .status(MsgStatus.FAILED)
                    .failReason(FailReasonHelper.normalize(reason, DEFAULT_SEND_FAIL_REASON))
                    .build());
        } catch (RuntimeException ex) {
            log.error("回写终态失败状态异常: messageId={}", messageId, ex);
        }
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

    private Long loadRecordId(String messageId) {
        MsgRecord record = msgRecordMapper.selectByMessageId(messageId);
        if (record == null) {
            throw new IllegalStateException("消息流水不存在: " + messageId);
        }
        return record.getId();
    }
}
