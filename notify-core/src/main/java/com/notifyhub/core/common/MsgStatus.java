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

    /**
     * 结果未知（调用供应商超时，请求已送达但未拿到确定答复）。
     *
     * <p>不可自动重投，等待供应商回执确认；超时无回执由扫尾任务转 {@link #FAILED}。</p>
     */
    public static final int UNKNOWN = 45;

    private MsgStatus() {
    }
}
