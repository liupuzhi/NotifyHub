package com.notifyhub.core.common;

/**
 * 统一 Redis Key 命名规范。
 */
public final class RedisKeys {

    private static final String BLACKLIST_PREFIX = "notify:blacklist:";
    private static final String TASK_STATUS_PREFIX = "notify:task:status:";
    private static final String TASK_CANCEL_PREFIX = "notify:task:cancel:";

    private RedisKeys() {
    }

    /** 渠道级黑名单 Set，例如 notify:blacklist:SMS */
    public static String blacklistKey(String channelType) {
        return BLACKLIST_PREFIX + channelType;
    }

    /** 群发任务状态与进度 Hash，例如 notify:task:status:TASK_xxx */
    public static String taskStatusKey(String taskId) {
        return TASK_STATUS_PREFIX + taskId;
    }

    /** 群发任务撤回标志 String，例如 notify:task:cancel:TASK_xxx */
    public static String taskCancelKey(String taskId) {
        return TASK_CANCEL_PREFIX + taskId;
    }
}
