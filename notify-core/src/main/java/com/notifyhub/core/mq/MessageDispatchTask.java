package com.notifyhub.core.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.rocketmq.common.message.MessageExt;

import java.io.IOException;

/**
 * 消息投递任务体，随 RocketMQ 消息投递给消费端完成真实外发。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MessageDispatchTask {

    /** 中台全局唯一消息 ID */
    private String messageId;

    /** 上游业务防重 ID */
    private String bizId;

    /** 模板编码 */
    private String templateCode;

    /** 渠道类型: SMS / EMAIL */
    private String channelType;

    /** 优先级: 1-高优 2-低优 */
    private Integer priority;

    /** 接收人 */
    private String receiver;

    /** 渲染后的最终文案 */
    private String renderedContent;

    /**
     * 从 RocketMQ 原始消息体反序列化。
     */
    public static MessageDispatchTask from(MessageExt message, ObjectMapper objectMapper) {
        try {
            return objectMapper.readValue(message.getBody(), MessageDispatchTask.class);
        } catch (IOException ex) {
            throw new IllegalStateException("反序列化消息体失败: msgId=" + message.getMsgId(), ex);
        }
    }
}
