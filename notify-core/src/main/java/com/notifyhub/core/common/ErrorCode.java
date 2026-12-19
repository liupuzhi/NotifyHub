package com.notifyhub.core.common;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 统一业务错误码枚举。
 */
@Getter
@AllArgsConstructor
public enum ErrorCode {

    SUCCESS(0, "success"),
    BAD_REQUEST(4001, "参数校验失败"),
    TEMPLATE_NOT_FOUND(4002, "消息模板不存在"),
    TEMPLATE_DISABLED(4003, "消息模板已停用"),
    TEMPLATE_VAR_MISSING(4004, "模板占位符参数缺失"),
    DUPLICATE_BIZ_ID(4005, "重复请求，请勿重复提交"),
    BLACKLIST_INTERCEPTED(4006, "命中黑名单拦截"),
    SENSITIVE_WORD_INTERCEPTED(4007, "触发敏感词拦截"),
    MESSAGE_NOT_FOUND(4008, "消息记录不存在"),
    TEMPLATE_ALREADY_EXISTS(4009, "消息模板编码已存在"),
    SMS_BILLING_LIMIT_EXCEEDED(4010, "短信计费条数超出上限"),
    TASK_NOT_FOUND(4011, "群发任务不存在"),
    /** 消息超过有效发送时间（如验证码过期），已直接作废不再补发 */
    MESSAGE_EXPIRED(4012, "消息超过有效发送时间，已自动作废"),
    UNAUTHORIZED(401, "未登录或登录凭证已失效"),
    FORBIDDEN(403, "功能未启用或无权访问"),
    SYSTEM_ERROR(5000, "系统内部异常"),
    /** 供应商明确拒绝（HTTP 4xx/5xx），请求未进入业务层，重试安全 */
    VENDOR_REJECTED(5001, "外部通道拒绝受理"),
    /** 连接未建立（端口不通/DNS 失败），请求未送达，重试安全 */
    VENDOR_UNREACHABLE(5002, "外部通道无法连接"),
    /** 读取超时：请求已送达但未拿到确定答复，可能已投递，不可自动重试 */
    VENDOR_TIMEOUT(5003, "外部通道响应超时，结果未知");

    private final int code;
    private final String message;
}
