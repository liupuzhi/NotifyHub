package com.notifyhub.mock.model;

/**
 * 供应商侧幂等记录状态枚举。
 */
public final class IdempotencyStatus {

    /** 已抢占、发送结果尚未回写 */
    public static final int IN_FLIGHT = 0;

    /** 已受理并回填外部流水号 */
    public static final int SUCCEEDED = 1;

    private IdempotencyStatus() {
    }
}
