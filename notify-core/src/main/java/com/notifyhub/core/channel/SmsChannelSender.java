package com.notifyhub.core.channel;

import com.notifyhub.core.client.SmsVendorGateway;
import com.notifyhub.core.mq.MessageDispatchTask;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 短信渠道发送策略：委托 {@link SmsVendorGateway} 完成主备容灾外发（VENDOR_A 优先，熔断/失败切流 VENDOR_B）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SmsChannelSender implements ChannelSender {

    public static final String CHANNEL_SMS = "SMS";

    private final SmsVendorGateway smsVendorGateway;

    @Override
    public String channelType() {
        return CHANNEL_SMS;
    }

    @Override
    public ChannelSendResult send(MessageDispatchTask task) {
        ChannelSendResult result = smsVendorGateway.send(
                task.getMessageId(), task.getReceiver(), task.getRenderedContent());
        log.info("短信发送成功: messageId={}, vendor={}, vendorMsgId={}",
                task.getMessageId(), result.vendorCode(), result.vendorMsgId());
        return result;
    }
}
