package com.notifyhub.core.mq;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.MsgStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.rocketmq.common.message.MessageExt;

import java.io.IOException;

/**
 * 统一消息流水状态事件，投递至 {@link MqTopics#MSG_LOG} 由攒批消费者异步归档落库。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class MsgLogEvent {

    /** 事件类型：初始建单（含完整基础字段，由 5.2 批量 UPSERT 落库） */
    public static final String TYPE_CREATE = "CREATE";

    /** 事件类型：状态推进（仅含变更字段，由 5.2 单向状态机条件更新） */
    public static final String TYPE_TRANSITION = "TRANSITION";

    /** 事件类型：{@link #TYPE_CREATE} 或 {@link #TYPE_TRANSITION} */
    private String eventType;

    /** 中台全局唯一消息 ID */
    private String messageId;

    /** 上游业务防重 ID（CREATE 事件填充） */
    private String bizId;

    /** 模板编码（CREATE 事件填充） */
    private String templateCode;

    /** 渠道类型快照：SMS / EMAIL（CREATE 事件填充） */
    private String channelType;

    /** 优先级快照：1-高优 2-低优（CREATE 事件填充） */
    private Integer priority;

    /** 接收人（CREATE 事件填充） */
    private String receiver;

    /** 渲染后的最终文案（CREATE 事件填充） */
    private String renderedContent;

    /** 实际供应商编码（20/30/40/45 填充） */
    private String vendorCode;

    /** 供应商外部流水号（20/30/40 填充） */
    private String vendorMsgId;

    /** 目标消息状态：10/20/30/40/45 */
    private Integer status;

    /** 失败或拦截原因（40/45 填充） */
    private String failReason;

    /** 失败错误码（40/45 填充） */
    private Integer errorCode;

    /** 最晚可发送截止时间戳（毫秒，CREATE 事件填充） */
    private Long expireAtMillis;

    /** 45 结果未知首次主动反查延迟秒数（仅 45 事件填充） */
    private Long initialQueryDelaySeconds;

    /** 40 失败后是否允许低优/邮件进入后台阶梯自动重投（仅消费端重试耗尽 40 事件填充） */
    private Boolean scheduleAutoRetry;

    /** 事件产生时间戳（毫秒） */
    private Long eventTimeMillis;

    /** 跨批次乱序延迟重投计数（供 5.2 LogArchiveConsumer 兜底上限控制，默认 0） */
    @Builder.Default
    private Integer redeliveryCount = 0;

    /**
     * 构造入口单条已受理（10）初始建单事件。
     */
    public static MsgLogEvent accepted(MessageDispatchTask task) {
        long now = task.getCreatedAtMillis() != null ? task.getCreatedAtMillis() : System.currentTimeMillis();
        return MsgLogEvent.builder()
                .eventType(TYPE_CREATE)
                .messageId(task.getMessageId())
                .bizId(task.getBizId())
                .templateCode(task.getTemplateCode())
                .channelType(task.getChannelType())
                .priority(task.getPriority())
                .receiver(task.getReceiver())
                .renderedContent(task.getRenderedContent())
                .status(MsgStatus.ACCEPTED)
                .expireAtMillis(task.getExpireAtMillis())
                .eventTimeMillis(now)
                .build();
    }

    /**
     * 构造群发分片单条已受理（10）初始建单事件。
     */
    public static MsgLogEvent accepted(BatchDispatchMessage batch, BatchDispatchItem item) {
        return MsgLogEvent.builder()
                .eventType(TYPE_CREATE)
                .messageId(item.getMessageId())
                .bizId(item.getBizId())
                .templateCode(batch.getTemplateCode())
                .channelType(batch.getChannelType())
                .priority(batch.getPriority())
                .receiver(item.getReceiver())
                .renderedContent(item.getRenderedContent())
                .status(MsgStatus.ACCEPTED)
                .expireAtMillis(batch.getExpireAtMillis())
                .eventTimeMillis(System.currentTimeMillis())
                .build();
    }

    /**
     * 构造群发分片命中撤回标记的拦截失败（40）建单事件。
     */
    public static MsgLogEvent batchCancelled(BatchDispatchMessage batch, BatchDispatchItem item, String reason) {
        return MsgLogEvent.builder()
                .eventType(TYPE_CREATE)
                .messageId(item.getMessageId())
                .bizId(item.getBizId())
                .templateCode(batch.getTemplateCode())
                .channelType(batch.getChannelType())
                .priority(batch.getPriority())
                .receiver(item.getReceiver())
                .renderedContent(item.getRenderedContent())
                .status(MsgStatus.FAILED)
                .failReason(reason)
                .scheduleAutoRetry(false)
                .expireAtMillis(batch.getExpireAtMillis())
                .eventTimeMillis(System.currentTimeMillis())
                .build();
    }

    /**
     * 构造通道已受理（20）状态推进事件。
     */
    public static MsgLogEvent vendorAccepted(String messageId, String vendorCode, String vendorMsgId) {
        return MsgLogEvent.builder()
                .eventType(TYPE_TRANSITION)
                .messageId(messageId)
                .vendorCode(vendorCode)
                .vendorMsgId(vendorMsgId)
                .status(MsgStatus.VENDOR_ACCEPTED)
                .eventTimeMillis(System.currentTimeMillis())
                .build();
    }

    /**
     * 构造已送达（30）状态推进事件（用于无异步回执的邮件直达或回执确认送达）。
     */
    public static MsgLogEvent delivered(String messageId, String vendorCode, String vendorMsgId) {
        return MsgLogEvent.builder()
                .eventType(TYPE_TRANSITION)
                .messageId(messageId)
                .vendorCode(vendorCode)
                .vendorMsgId(vendorMsgId)
                .status(MsgStatus.DELIVERED)
                .eventTimeMillis(System.currentTimeMillis())
                .build();
    }

    /**
     * 构造终态失败（40）状态推进事件。
     */
    public static MsgLogEvent failed(String messageId,
                                     String vendorCode,
                                     String vendorMsgId,
                                     Integer errorCode,
                                     String failReason,
                                     Boolean scheduleAutoRetry) {
        return MsgLogEvent.builder()
                .eventType(TYPE_TRANSITION)
                .messageId(messageId)
                .vendorCode(vendorCode)
                .vendorMsgId(vendorMsgId)
                .status(MsgStatus.FAILED)
                .errorCode(errorCode)
                .failReason(failReason)
                .scheduleAutoRetry(scheduleAutoRetry)
                .eventTimeMillis(System.currentTimeMillis())
                .build();
    }

    /**
     * 构造结果未知（45）状态推进事件（供应商读超时 5003）。
     */
    public static MsgLogEvent unknown(String messageId,
                                      String vendorCode,
                                      Integer errorCode,
                                      String failReason,
                                      long initialQueryDelaySeconds) {
        return MsgLogEvent.builder()
                .eventType(TYPE_TRANSITION)
                .messageId(messageId)
                .vendorCode(vendorCode)
                .status(MsgStatus.UNKNOWN)
                .errorCode(errorCode)
                .failReason(failReason)
                .initialQueryDelaySeconds(Math.max(0L, initialQueryDelaySeconds))
                .eventTimeMillis(System.currentTimeMillis())
                .build();
    }

    /**
     * 判断当前事件是否为初始建单事件（携带完整基础字段）。
     */
    @JsonIgnore
    public boolean isCreateEvent() {
        return TYPE_CREATE.equals(eventType);
    }

    /**
     * 从 RocketMQ 原始消息体反序列化日志事件。
     */
    public static MsgLogEvent from(MessageExt message, ObjectMapper objectMapper) {
        try {
            return objectMapper.readValue(message.getBody(), MsgLogEvent.class);
        } catch (IOException ex) {
            throw new IllegalStateException("反序列化日志事件失败: msgId=" + message.getMsgId(), ex);
        }
    }
}
