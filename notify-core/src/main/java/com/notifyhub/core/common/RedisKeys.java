package com.notifyhub.core.common;

/**
 * 统一 Redis Key 命名规范。
 */
public final class RedisKeys {

    private static final String BLACKLIST_PREFIX = "notify:blacklist:";
    private static final String TASK_STATUS_PREFIX = "notify:task:status:";
    private static final String TASK_CANCEL_PREFIX = "notify:task:cancel:";
    private static final String TEMPLATE_CACHE_PREFIX = "notify:template:";
    private static final String IDEMPOTENCY_PREFIX = "notify:idem:";
    private static final String DISPATCH_CLAIM_PREFIX = "notify:dispatch:claim:";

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

    /** 消息模板二级缓存 String（JSON 或空值占位符），例如 notify:template:SMS_LOGIN_OTP */
    public static String templateCacheKey(String templateCode) {
        return TEMPLATE_CACHE_PREFIX + templateCode;
    }

    /** 单条消息发送防重键 String（SETNX），例如 notify:idem:ORDER_1001 */
    public static String idempotencyKey(String bizId) {
        return IDEMPOTENCY_PREFIX + bizId;
    }

    /** 消费端外发幂等抢占锁 String（SETNX），例如 notify:dispatch:claim:MSG_xxx */
    public static String dispatchClaimKey(String messageId) {
        return DISPATCH_CLAIM_PREFIX + messageId;
    }
}
