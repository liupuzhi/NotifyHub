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
     * <p>失败时应抛出带明确错误码的 {@link com.notifyhub.core.common.BizException}：
     * 「确定未送达」的错误码允许消费端重投，「结果未知」的错误码则直接落 unknown 状态。</p>
     */
    ChannelSendResult send(MessageDispatchTask task);
}
