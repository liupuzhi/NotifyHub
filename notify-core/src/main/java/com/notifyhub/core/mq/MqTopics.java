package com.notifyhub.core.mq;

/**
 * 消息投递主题常量（按渠道与优先级物理隔离）。
 */
public final class MqTopics {

    /** 高优实时短信（验证码、交易通知） */
    public static final String SMS_HIGH = "MSG_SMS_HIGH_TOPIC";

    /** 低优营销短信（群发、活动推送） */
    public static final String SMS_LOW = "MSG_SMS_LOW_TOPIC";

    /** 邮件渠道 */
    public static final String EMAIL = "MSG_EMAIL_TOPIC";

    /** 群发任务撤回广播主题（BROADCASTING 模式通知所有节点秒级刷新本地 Caffeine 撤回集合） */
    public static final String TASK_CANCEL = "MSG_TASK_CANCEL_TOPIC";

    /** 消息模板热更新广播主题（BROADCASTING 模式通知所有节点精准失效本地 Caffeine 模板缓存） */
    public static final String TEMPLATE_REFRESH = "MSG_TEMPLATE_REFRESH_TOPIC";

    /** 消息流水异步日志总线主题（状态 10/20/30/40/45 统一经此主题攒批落库） */
    public static final String MSG_LOG = "MSG_LOG_TOPIC";

    /** 群发批消息 Tag（在同一低优主题下区分单条消息与分片批消息） */
    public static final String TAG_BATCH = "BATCH";

    /** 低优短信批消息投递目的地（Topic:Tag 格式） */
    public static final String SMS_LOW_BATCH_DESTINATION = SMS_LOW + ":" + TAG_BATCH;

    private static final String CHANNEL_EMAIL = "EMAIL";
    private static final int HIGH_PRIORITY = 1;

    private MqTopics() {
    }

    /**
     * 按渠道与优先级路由到物理隔离的投递主题，供入口投递与扫尾补偿共用。
     */
    public static String resolveTopic(String channelType, Integer priority) {
        if (CHANNEL_EMAIL.equals(channelType)) {
            return EMAIL;
        }
        return Integer.valueOf(HIGH_PRIORITY).equals(priority) ? SMS_HIGH : SMS_LOW;
    }
}
