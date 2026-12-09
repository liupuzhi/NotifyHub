package com.notifyhub.core.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.TemplateRefreshEvent;
import com.notifyhub.core.service.TemplateCacheService;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.ConsumeMode;
import org.apache.rocketmq.spring.annotation.MessageModel;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 模板热更新广播消费者（{@link MessageModel#BROADCASTING}）。
 *
 * <p>每个 {@code notify-core} 实例独立消费广播消息，收到后精准失效本节点 Caffeine L1 中的旧模板，
 * 下一次读请求直接从已同步更新的 Redis L2 拉取新版模板，实现多实例毫秒级热更新。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "notify.mq.consumers-enabled", havingValue = "true", matchIfMissing = true)
@RocketMQMessageListener(
        topic = MqTopics.TEMPLATE_REFRESH,
        consumerGroup = "notify-core-template-refresh-group",
        messageModel = MessageModel.BROADCASTING,
        consumeMode = ConsumeMode.CONCURRENTLY,
        consumeThreadNumber = 2,
        consumeThreadMax = 4)
public class TemplateRefreshConsumer implements RocketMQListener<MessageExt> {

    private final TemplateCacheService templateCacheService;
    private final ObjectMapper objectMapper;

    public TemplateRefreshConsumer(TemplateCacheService templateCacheService, ObjectMapper objectMapper) {
        this.templateCacheService = templateCacheService;
        this.objectMapper = objectMapper;
    }

    @Override
    public void onMessage(MessageExt message) {
        TemplateRefreshEvent event;
        try {
            event = TemplateRefreshEvent.from(message, objectMapper);
        } catch (RuntimeException ex) {
            log.error("[ALERT] 模板热更新广播消息反序列化失败，忽略毒消息: msgId={}, error={}",
                    message.getMsgId(), ex.getMessage(), ex);
            return;
        }
        if (event == null || !StringUtils.hasText(event.getTemplateCode())) {
            log.warn("收到空 templateCode 的模板热更新广播消息，已忽略: msgId={}", message.getMsgId());
            return;
        }
        templateCacheService.invalidateLocal(event.getTemplateCode());
        log.info("收到模板热更新广播，已精准失效本地 Caffeine 缓存: templateCode={}, updatedAt={}, msgId={}",
                event.getTemplateCode(), event.getUpdatedAt(), message.getMsgId());
    }
}
