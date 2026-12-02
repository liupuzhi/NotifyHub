package com.notifyhub.core.common;

/**
 * 消息状态及渠道常量定义。
 */
public final class MsgStatus {

    /** 已受理 */
    public static final int ACCEPTED = 10;

    /** 通道已受理 */
    public static final int VENDOR_ACCEPTED = 20;

    /** 已送达 */
    public static final int DELIVERED = 30;

    /** 终态失败 */
    public static final int FAILED = 40;

    private MsgStatus() {
    }
}
