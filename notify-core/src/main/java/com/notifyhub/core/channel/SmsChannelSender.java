package com.notifyhub.core.channel;

import com.notifyhub.core.client.VendorClient;
import com.notifyhub.core.mq.MessageDispatchTask;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 短信渠道发送策略：调用主供应商 VENDOR_A。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SmsChannelSender implements ChannelSender {

    public static final String CHANNEL_SMS = "SMS";

    private final VendorClient vendorClient;

    @Override
    public String channelType() {
        return CHANNEL_SMS;
    }

    @Override
    public ChannelSendResult send(MessageDispatchTask task) {
        String vendorMsgId = vendorClient.sendViaVendorA(
                task.getMessageId(), task.getReceiver(), task.getRenderedContent());
        log.info("短信发送成功: messageId={}, vendor={}, vendorMsgId={}",
                task.getMessageId(), VendorClient.VENDOR_A_CODE, vendorMsgId);
        return ChannelSendResult.of(VendorClient.VENDOR_A_CODE, vendorMsgId);
    }
}
