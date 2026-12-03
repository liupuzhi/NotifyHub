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

    private MqTopics() {
    }
}
