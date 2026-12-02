package com.notifyhub.core.common;

import org.springframework.util.StringUtils;

/**
 * 失败原因文本规范化工具（匹配数据库 fail_reason VARCHAR(255) 限制）。
 */
public final class FailReasonHelper {

    public static final int MAX_FAIL_REASON_LENGTH = 255;

    private FailReasonHelper() {
    }

    /**
     * 规范化失败原因：空白时回退默认值，超长时安全截断至 255 字符。
     */
    public static String normalize(String reason, String defaultReason) {
        String text = StringUtils.hasText(reason) ? reason.trim() : defaultReason;
        return truncate(text, MAX_FAIL_REASON_LENGTH);
    }

    /**
     * 按最大长度安全截断字符串。
     */
    public static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
