package com.notifyhub.core.mq;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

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
}
