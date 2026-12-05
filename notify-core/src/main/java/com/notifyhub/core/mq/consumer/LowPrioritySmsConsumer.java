package com.notifyhub.core.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.mq.ConsumerSendBridge;
import com.notifyhub.core.mq.MessageDispatchTask;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.ConsumeMode;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 低优营销短信消费者（群发、活动推送）。
 *
 * <p>同步外发：方法正常返回才会 ACK，异常则交由 RocketMQ 重投。
 * 超时等「结果未知」情况直接 ACK 并落 45 状态，不重投以防重复发送。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "notify.mq.consumers-enabled", havingValue = "true", matchIfMissing = true)
@RocketMQMessageListener(
        topic = "MSG_SMS_LOW_TOPIC",
        consumerGroup = "notify-core-sms-low-group",
        consumeMode = ConsumeMode.CONCURRENTLY,
        consumeThreadNumber = 4,
        consumeThreadMax = 16,
        maxReconsumeTimes = 3)
public class LowPrioritySmsConsumer implements RocketMQListener<MessageExt> {

    /** 与注解 maxReconsumeTimes=3 对应：RocketMQ 共投递 3 次，reconsumeTimes 取值为 0/1/2 */
    private static final int LAST_RECONSUME_TIME = 2;

    private final ConsumerSendBridge sendBridge;
    private final ObjectMapper objectMapper;

    public LowPrioritySmsConsumer(ConsumerSendBridge sendBridge, ObjectMapper objectMapper) {
        this.sendBridge = sendBridge;
        this.objectMapper = objectMapper;
    }

    @Override
    public void onMessage(MessageExt message) {
        MessageDispatchTask task = MessageDispatchTask.from(message, objectMapper);
        log.info("消费低优短信: messageId={}, reconsumeTimes={}",
                task.getMessageId(), message.getReconsumeTimes());
        sendBridge.dispatch(task, message.getReconsumeTimes(), LAST_RECONSUME_TIME, "低优短信");
    }
}
