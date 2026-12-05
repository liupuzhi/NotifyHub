package com.notifyhub.core.channel;

/**
 * 渠道外发结果。
 */
public record ChannelSendResult(String vendorCode, String vendorMsgId) {

    public static ChannelSendResult of(String vendorCode, String vendorMsgId) {
        return new ChannelSendResult(vendorCode, vendorMsgId);
    }
}
