package com.notifyhub.core.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.rocketmq.common.message.MessageExt;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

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

    /** 任务创建时间戳（毫秒），供事务回查判断慢提交宽限窗口 */
    private Long createdAtMillis;

    /** 最晚可发送截止时间戳（毫秒），超过后不再外发或补发（验证码等短时效消息过期即弃） */
    private Long expireAtMillis;

    /**
     * 判断当前消息是否已超过有效发送截止时间。
     */
    public boolean isExpired(long nowMillis) {
        return expireAtMillis != null && nowMillis > expireAtMillis;
    }

    /**
     * 将毫秒时间戳转换为系统时区 {@link LocalDateTime}（精确到秒，与 MySQL DATETIME 对齐）。
     */
    public static LocalDateTime toLocalDateTime(Long epochMillis) {
        if (epochMillis == null) {
            return null;
        }
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault())
                .withNano(0);
    }

    /**
     * 将 {@link LocalDateTime} 转换为毫秒时间戳，供补偿重投回填任务体。
     */
    public static Long toEpochMillis(LocalDateTime dateTime) {
        if (dateTime == null) {
            return null;
        }
        return dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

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
