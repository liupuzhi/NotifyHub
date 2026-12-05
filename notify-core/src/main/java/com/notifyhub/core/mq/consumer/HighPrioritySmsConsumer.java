package com.notifyhub.core.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.mq.MessageDispatchExecutor;
import com.notifyhub.core.mq.MessageDispatchTask;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.ConsumeMode;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 高优实时短信消费者（验证码、交易通知）。
 *
 * <p>同步外发：方法正常返回才会 ACK，异常则交由 RocketMQ 重投；
 * 重投次数耗尽后落库终态失败并 ACK，避免无限重试。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "notify.mq.consumers-enabled", havingValue = "true", matchIfMissing = true)
@RocketMQMessageListener(
        topic = "MSG_SMS_HIGH_TOPIC",
        consumerGroup = "notify-core-sms-high-group",
        consumeMode = ConsumeMode.CONCURRENTLY,
        consumeThreadNumber = 8,
        consumeThreadMax = 32,
        maxReconsumeTimes = 3)
public class HighPrioritySmsConsumer implements RocketMQListener<MessageExt> {

    /** 与注解 maxReconsumeTimes=3 对应：RocketMQ 共投递 3 次，reconsumeTimes 取值为 0/1/2 */
    private static final int LAST_RECONSUME_TIME = 2;

    private final MessageDispatchExecutor dispatchExecutor;
    private final ObjectMapper objectMapper;

    public HighPrioritySmsConsumer(MessageDispatchExecutor dispatchExecutor, ObjectMapper objectMapper) {
        this.dispatchExecutor = dispatchExecutor;
        this.objectMapper = objectMapper;
    }

    @Override
    public void onMessage(MessageExt message) {
        MessageDispatchTask task = MessageDispatchTask.from(message, objectMapper);
        log.info("消费高优短信: messageId={}, reconsumeTimes={}",
                task.getMessageId(), message.getReconsumeTimes());
        try {
            dispatchExecutor.sendAndUpdate(task);
        } catch (RuntimeException ex) {
            boolean exhausted = message.getReconsumeTimes() >= LAST_RECONSUME_TIME;
            log.warn("高优短信外发失败: messageId={}, reconsumeTimes={}, exhausted={}, error={}",
                    task.getMessageId(), message.getReconsumeTimes(), exhausted, ex.getMessage());
            if (exhausted) {
                dispatchExecutor.markFailed(task.getMessageId(), ex.getMessage());
                return;
            }
            throw ex;
        }
    }
}
