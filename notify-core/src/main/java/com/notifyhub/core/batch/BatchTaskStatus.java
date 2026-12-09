package com.notifyhub.core.batch;

/**
 * 群发任务在 Redis 中的生命周期状态。
 */
public enum BatchTaskStatus {
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED
}
