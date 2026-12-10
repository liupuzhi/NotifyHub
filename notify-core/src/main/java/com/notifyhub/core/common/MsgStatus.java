package com.notifyhub.core.common;

/**
 * 消息状态及渠道常量定义。
 */
public final class MsgStatus {

    /** 已受理 */
    public static final int ACCEPTED = 10;

    /**
     * 发送中（已被某个消费者抢占）。
     *
     * <p>消费者外发前先用条件更新把状态从 {@link #ACCEPTED} 改为本状态，
     * 抢到的一方才有权调用供应商，重复投递的消息因状态已变而直接丢弃。
     * 外发失败可重试时回退到 {@link #ACCEPTED}，超时则直接转 {@link #UNKNOWN}。</p>
     */
    public static final int SENDING = 15;

    /** 通道已受理 */
    public static final int VENDOR_ACCEPTED = 20;

    /** 已送达 */
    public static final int DELIVERED = 30;

    /** 终态失败 */
    public static final int FAILED = 40;

    /**
     * 结果未知（调用供应商超时或 15 发送中失联，请求可能已送达但未拿到确定答复）。
     *
     * <p>等待供应商异步回执或对账线程阶梯反查确认：查单确认已受理则晋升 {@link #VENDOR_ACCEPTED}，
     * 明确查无记录（{@code NOT_FOUND}）由补偿策略决定低优退回 {@link #ACCEPTED} 或高优落 {@link #FAILED}，
     * 多次查单无果则保守收敛为 {@link #FAILED}（错误码 5003）。</p>
     */
    public static final int UNKNOWN = 45;

    private MsgStatus() {
    }
}
