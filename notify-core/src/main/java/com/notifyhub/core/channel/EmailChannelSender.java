package com.notifyhub.core.channel;

import com.notifyhub.core.mq.MessageDispatchTask;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 邮件渠道发送策略：V2 阶段先以日志模拟外发。
 */
@Slf4j
@Component
public class EmailChannelSender implements ChannelSender {

    public static final String CHANNEL_EMAIL = "EMAIL";
    public static final String EMAIL_VENDOR_CODE = "EMAIL_MOCK";

    @Override
    public String channelType() {
        return CHANNEL_EMAIL;
    }

    @Override
    public ChannelSendResult send(MessageDispatchTask task) {
        log.info("邮件发送(模拟): messageId={}, receiver={}, content={}",
                task.getMessageId(), task.getReceiver(), task.getRenderedContent());
        String vendorMsgId = "EM_" + UUID.randomUUID().toString().replace("-", "");
        // 邮件渠道无外部异步送达回执，外发成功后直接视为终态送达(30)，避免滞留 20
        return ChannelSendResult.delivered(EMAIL_VENDOR_CODE, vendorMsgId);
    }
}
