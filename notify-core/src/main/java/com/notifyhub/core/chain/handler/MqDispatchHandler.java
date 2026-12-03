package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MqTopics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 节点 5：写入初始流水（status=10）后按渠道与优先级投递 RocketMQ。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MqDispatchHandler extends SendHandler {

    private static final String CHANNEL_EMAIL = "EMAIL";
    private static final int HIGH_PRIORITY = 1;
    private static final String MESSAGE_ID_PREFIX = "MSG_";

    private final MsgRecordMapper msgRecordMapper;
    private final RocketMQTemplate rocketMQTemplate;

    @Override
    protected void doHandle(SendContext context) {
        String messageId = generateMessageId();

        MsgRecord record = MsgRecord.builder()
                .messageId(messageId)
                .bizId(context.getBizId())
                .templateCode(context.getTemplateCode())
                .receiver(context.getReceiver())
                .renderedContent(context.getRenderedContent())
                .status(MsgStatus.ACCEPTED)
                .build();
        insertInitialRecord(record);

        MessageDispatchTask task = MessageDispatchTask.builder()
                .messageId(messageId)
                .bizId(context.getBizId())
                .templateCode(context.getTemplateCode())
                .channelType(context.getChannelType())
                .priority(context.getPriority())
                .receiver(context.getReceiver())
                .renderedContent(context.getRenderedContent())
                .build();

        String topic = resolveTopic(context.getChannelType(), context.getPriority());
        try {
            SendStatus sendStatus = rocketMQTemplate.syncSend(topic, task).getSendStatus();
            if (sendStatus != SendStatus.SEND_OK) {
                throw new BizException(ErrorCode.SYSTEM_ERROR, "消息投递状态异常: " + sendStatus);
            }
        } catch (RuntimeException ex) {
            log.error("消息投递MQ失败: messageId={}, topic={}", messageId, topic, ex);
            markDispatchFailed(record.getId(), ex.getMessage());
            throw new BizException(ErrorCode.SYSTEM_ERROR,
                    FailReasonHelper.normalize(ex.getMessage(), "消息投递MQ失败"));
        }

        context.setMessageId(messageId);
        proceed(context);
    }

    /**
     * 按渠道与优先级路由到物理隔离的主题。
     */
    String resolveTopic(String channelType, Integer priority) {
        if (CHANNEL_EMAIL.equals(channelType)) {
            return MqTopics.EMAIL;
        }
        return Integer.valueOf(HIGH_PRIORITY).equals(priority) ? MqTopics.SMS_HIGH : MqTopics.SMS_LOW;
    }

    private void insertInitialRecord(MsgRecord record) {
        try {
            msgRecordMapper.insert(record);
        } catch (DuplicateKeyException ex) {
            log.warn("触发数据库唯一索引冲突(重复bizId): bizId={}", record.getBizId());
            throw new BizException(ErrorCode.DUPLICATE_BIZ_ID);
        }
    }

    private void markDispatchFailed(Long recordId, String reason) {
        try {
            msgRecordMapper.updateById(MsgRecord.builder()
                    .id(recordId)
                    .status(MsgStatus.FAILED)
                    .failReason(FailReasonHelper.normalize(reason, "消息投递MQ失败"))
                    .build());
        } catch (RuntimeException dbEx) {
            log.error("更新消息投递失败状态异常: recordId={}", recordId, dbEx);
        }
    }

    private String generateMessageId() {
        return MESSAGE_ID_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }
}
