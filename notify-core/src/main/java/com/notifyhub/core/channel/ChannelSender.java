package com.notifyhub.core.channel;

import com.notifyhub.core.mq.MessageDispatchTask;

/**
 * 渠道发送策略。新增渠道只需实现本接口并注册为 Spring Bean，主链路与消费者零改动。
 */
public interface ChannelSender {

    /**
     * 返回该策略支持的渠道类型（与 msg_template.channel_type 一致）。
     */
    String channelType();

    /**
     * 执行真实外发并返回供应商编码与外部流水号。
     *
     * @throws RuntimeException 外发失败时抛出，由消费者统一落库为终态失败
     */
    ChannelSendResult send(MessageDispatchTask task);
}
