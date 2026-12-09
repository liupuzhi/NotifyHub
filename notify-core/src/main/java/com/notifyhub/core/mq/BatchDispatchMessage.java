package com.notifyhub.core.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.rocketmq.common.message.MessageExt;

import java.io.IOException;
import java.util.List;

/**
 * 群发分片批消息体，每个分片最多承载 500 条低优消息。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BatchDispatchMessage {

    /** 群发任务全局唯一 ID */
    private String taskId;

    /** 分片序号（从 1 开始递增） */
    private int batchNo;

    /** 模板编码 */
    private String templateCode;

    /** 渠道类型（当前群发固定为 SMS） */
    private String channelType;

    /** 优先级（群发强制走低优 2，避免挤占高优验证码链路） */
    private Integer priority;

    /** 本批消息最晚可发送截止时间戳（毫秒） */
    private Long expireAtMillis;

    /** 本批消息明细列表 */
    private List<BatchDispatchItem> items;

    /**
     * 从 RocketMQ 原始消息体反序列化。
     */
    public static BatchDispatchMessage from(MessageExt message, ObjectMapper objectMapper) {
        try {
            return objectMapper.readValue(message.getBody(), BatchDispatchMessage.class);
        } catch (IOException ex) {
            throw new IllegalStateException("反序列化群发批消息体失败: msgId=" + message.getMsgId(), ex);
        }
    }
}
