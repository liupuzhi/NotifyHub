package com.notifyhub.core.channel;

/**
 * 渠道外发结果。
 *
 * @param vendorCode           实际外部通道编码
 * @param vendorMsgId          通道返回的外部流水号
 * @param deliveredImmediately 是否无需等待异步回执即视为终态送达（如当前无回执的 EMAIL 渠道）
 */
public record ChannelSendResult(String vendorCode, String vendorMsgId, boolean deliveredImmediately) {

    /**
     * 通道已受理，等待外部异步送达回执或主动反查收敛（落 {@code 20}）。
     */
    public static ChannelSendResult of(String vendorCode, String vendorMsgId) {
        return new ChannelSendResult(vendorCode, vendorMsgId, false);
    }

    /**
     * 无异步回执渠道外发成功，直接视为终态送达（落 {@code 30}）。
     */
    public static ChannelSendResult delivered(String vendorCode, String vendorMsgId) {
        return new ChannelSendResult(vendorCode, vendorMsgId, true);
    }
}
