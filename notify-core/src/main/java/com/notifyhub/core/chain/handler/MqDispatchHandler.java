package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.config.LogBusProperties;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.MsgLogEvent;
import com.notifyhub.core.mq.MsgLogEventPublisher;
import com.notifyhub.core.mq.TransactionalMessageSender;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 节点 5：消息入队与受理事件投递。
 *
 * <ul>
 *   <li>V5 日志总线模式（{@code notify.log-bus.enabled=true}）：入口零同步写 MySQL，先向
 *       {@link MqTopics#MSG_LOG} 投递 {@code 10 已受理} 事件，再向物理隔离主题投递发送任务；</li>
 *   <li>V4 同步直写模式（{@code notify.log-bus.enabled=false}）：经事务消息同步落 {@code 10} 流水并投递。</li>
 * </ul>
 */
@Slf4j
@Component
public class MqDispatchHandler extends SendHandler {

    private static final String MESSAGE_ID_PREFIX = "MSG_";

    private final TransactionalMessageSender messageSender;
    private final StatusReaperProperties statusProperties;
    private final LogBusProperties logBusProperties;
    private final MsgLogEventPublisher msgLogEventPublisher;
    private final RocketMQTemplate rocketMQTemplate;

    public MqDispatchHandler(TransactionalMessageSender messageSender,
                             StatusReaperProperties statusProperties) {
        this(messageSender, statusProperties, new LogBusProperties(), null, null);
    }

    @Autowired
    public MqDispatchHandler(TransactionalMessageSender messageSender,
                             StatusReaperProperties statusProperties,
                             LogBusProperties logBusProperties,
                             MsgLogEventPublisher msgLogEventPublisher,
                             RocketMQTemplate rocketMQTemplate) {
        this.messageSender = messageSender;
        this.statusProperties = statusProperties;
        this.logBusProperties = logBusProperties;
        this.msgLogEventPublisher = msgLogEventPublisher;
        this.rocketMQTemplate = rocketMQTemplate;
    }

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
        if (isLogBusEnabled()) {
            dispatchViaLogBus(topic, task);
        } else {
            messageSender.dispatch(topic, task);
        }

        context.setMessageId(messageId);
        proceed(context);
    }

    private void dispatchViaLogBus(String topic, MessageDispatchTask task) {
        // 1. 先投递业务发送任务：若 Broker 不可用直接抛异常，IdempotencyHandler 干净释放 bizId，不在日志总线留脏 10 占用 uk_biz_id
        SendResult result;
        try {
            result = rocketMQTemplate.syncSend(
                    topic,
                    MessageBuilder.withPayload(task)
                            .setHeader(RocketMQHeaders.KEYS, task.getMessageId())
                            .build(),
                    Math.max(500L, logBusProperties.getSendTimeoutMs()));
        } catch (RuntimeException ex) {
            log.error("消息投递MQ失败: messageId={}, topic={}", task.getMessageId(), topic, ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR,
                    FailReasonHelper.normalize(ex.getMessage(), "消息投递MQ失败"));
        }

        if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
            String sendStatus = result == null ? "null" : String.valueOf(result.getSendStatus());
            throw new BizException(ErrorCode.SYSTEM_ERROR, "消息投递状态异常: " + sendStatus);
        }

        // 2. 业务任务已入队，再投递 10 已受理初始事件至 MSG_LOG_TOPIC（零同步写 MySQL）；
        //    若瞬间抖动失败先重试 1 次，仍失败只打 [ALERT] 而不抛异常，避免上游因释放 bizId 重试导致重复发短信
        MsgLogEvent acceptedEvent = MsgLogEvent.accepted(task);
        if (!msgLogEventPublisher.publishQuietly(acceptedEvent)
                && !msgLogEventPublisher.publishQuietly(acceptedEvent)) {
            log.error("[ALERT] 业务任务已入队但 10 已受理事件两次投递 MSG_LOG_TOPIC 均失败，保留 bizId 防重并等待人工核对: "
                            + "messageId={}, bizId={}, templateCode={}, receiver={}",
                    task.getMessageId(), task.getBizId(), task.getTemplateCode(), task.getReceiver());
        }
    }

    private boolean isLogBusEnabled() {
        return logBusProperties != null && logBusProperties.isEnabled();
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
