package com.notifyhub.core.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.batch.TaskCancelChecker;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.TaskCancelEvent;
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
 * 群发任务撤回广播消费者（{@link MessageModel#BROADCASTING}）。
 *
 * <p>每个 {@code notify-core} 实例独立消费广播消息，收到后毫秒级刷新本节点的
 * Caffeine 撤回集合并失效进行中短缓存，使本机所有低优消费者线程在下一条外发前立即停发。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "notify.mq.consumers-enabled", havingValue = "true", matchIfMissing = true)
@RocketMQMessageListener(
        topic = MqTopics.TASK_CANCEL,
        consumerGroup = "notify-core-task-cancel-group",
        messageModel = MessageModel.BROADCASTING,
        consumeMode = ConsumeMode.CONCURRENTLY,
        consumeThreadNumber = 2,
        consumeThreadMax = 4)
public class TaskCancelBroadcastConsumer implements RocketMQListener<MessageExt> {

    private final TaskCancelChecker taskCancelChecker;
    private final ObjectMapper objectMapper;

    public TaskCancelBroadcastConsumer(TaskCancelChecker taskCancelChecker, ObjectMapper objectMapper) {
        this.taskCancelChecker = taskCancelChecker;
        this.objectMapper = objectMapper;
    }

    @Override
    public void onMessage(MessageExt message) {
        TaskCancelEvent event;
        try {
            event = TaskCancelEvent.from(message, objectMapper);
        } catch (RuntimeException ex) {
            log.error("[ALERT] 群发撤回广播消息反序列化失败，忽略毒消息: msgId={}, error={}",
                    message.getMsgId(), ex.getMessage(), ex);
            return;
        }
        if (event == null || !StringUtils.hasText(event.getTaskId())) {
            log.warn("收到空 taskId 的群发撤回广播消息，已忽略: msgId={}", message.getMsgId());
            return;
        }
        taskCancelChecker.markLocalCancelled(event.getTaskId());
        log.info("收到群发任务撤回广播，已刷新本地 Caffeine 撤回集合: taskId={}, cancelledAt={}, msgId={}",
                event.getTaskId(), event.getCancelledAt(), message.getMsgId());
    }
}
