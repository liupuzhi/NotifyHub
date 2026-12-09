package com.notifyhub.core.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.rocketmq.common.message.MessageExt;

import java.io.IOException;

/**
 * 群发任务撤回广播事件，经 {@link MqTopics#TASK_CANCEL} 以 BROADCASTING 模式通知所有节点刷新本地缓存。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskCancelEvent {

    /** 被撤回的群发任务 ID */
    private String taskId;

    /** 撤回触发时间（ISO-8601） */
    private String cancelledAt;

    /**
     * 从 RocketMQ 原始消息体反序列化。
     */
    public static TaskCancelEvent from(MessageExt message, ObjectMapper objectMapper) {
        try {
            return objectMapper.readValue(message.getBody(), TaskCancelEvent.class);
        } catch (IOException ex) {
            throw new IllegalStateException("反序列化群发撤回广播事件失败: msgId=" + message.getMsgId(), ex);
        }
    }
}
