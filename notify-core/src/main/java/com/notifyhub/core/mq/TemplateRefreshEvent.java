package com.notifyhub.core.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.rocketmq.common.message.MessageExt;

import java.io.IOException;

/**
 * 模板变更热更新广播事件，经 {@link MqTopics#TEMPLATE_REFRESH} 以 BROADCASTING 模式通知全集群失效 L1 缓存。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TemplateRefreshEvent {

    /** 发生变更的模板编码 */
    private String templateCode;

    /** 变更时间（ISO-8601） */
    private String updatedAt;

    /**
     * 从 RocketMQ 原始消息体反序列化。
     */
    public static TemplateRefreshEvent from(MessageExt message, ObjectMapper objectMapper) {
        try {
            return objectMapper.readValue(message.getBody(), TemplateRefreshEvent.class);
        } catch (IOException ex) {
            throw new IllegalStateException("反序列化模板刷新广播事件失败: msgId=" + message.getMsgId(), ex);
        }
    }
}
