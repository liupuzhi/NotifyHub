package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.TransactionalMessageSender;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 节点 5：以事务消息投递发送任务，入口流水由本地事务监听器写入。
 */
@Component
@RequiredArgsConstructor
public class MqDispatchHandler extends SendHandler {

    private static final String CHANNEL_EMAIL = "EMAIL";
    private static final int HIGH_PRIORITY = 1;
    private static final String MESSAGE_ID_PREFIX = "MSG_";

    private final TransactionalMessageSender messageSender;

    @Override
    protected void doHandle(SendContext context) {
        String messageId = generateMessageId();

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
        messageSender.dispatch(topic, task);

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

    private String generateMessageId() {
        return MESSAGE_ID_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }
}
