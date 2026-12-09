package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.model.entity.MsgTemplate;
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

    private static final String MESSAGE_ID_PREFIX = "MSG_";

    private final TransactionalMessageSender messageSender;
    private final StatusReaperProperties statusProperties;

    @Override
    protected void doHandle(SendContext context) {
        String messageId = generateMessageId();
        long nowMillis = System.currentTimeMillis();
        long ttlSeconds = resolveTtlSeconds(context);
        long expireAtMillis = nowMillis + ttlSeconds * 1000L;

        MessageDispatchTask task = MessageDispatchTask.builder()
                .messageId(messageId)
                .bizId(context.getBizId())
                .templateCode(context.getTemplateCode())
                .channelType(context.getChannelType())
                .priority(context.getPriority())
                .receiver(context.getReceiver())
                .renderedContent(context.getRenderedContent())
                .createdAtMillis(nowMillis)
                .expireAtMillis(expireAtMillis)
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
        return MqTopics.resolveTopic(channelType, priority);
    }

    /**
     * 计算消息有效发送时长（秒）：单次请求指定 &gt; 模板配置 &gt; 渠道/优先级默认值。
     */
    long resolveTtlSeconds(SendContext context) {
        Integer reqTtl = context.getReq() != null ? context.getReq().getTtlSeconds() : null;
        if (reqTtl != null && reqTtl > 0) {
            return reqTtl;
        }
        MsgTemplate template = context.getTemplate();
        if (template != null && template.getTtlSeconds() != null && template.getTtlSeconds() > 0) {
            return template.getTtlSeconds();
        }
        return statusProperties.resolveDefaultTtlSeconds(context.getChannelType(), context.getPriority());
    }

    private String generateMessageId() {
        return MESSAGE_ID_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }
}
