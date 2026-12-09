package com.notifyhub.core.common;

import org.springframework.util.StringUtils;

import java.util.regex.Pattern;

/**
 * 按渠道类型校验接收人（手机号 / 邮箱）格式。
 */
public final class ReceiverFormatValidator {

    private static final Pattern MOBILE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+$");

    private ReceiverFormatValidator() {
    }

    /**
     * 判断接收人格式是否符合指定渠道要求。
     */
    public static boolean isValid(String channelType, String receiver) {
        String normalized = normalize(receiver);
        if (normalized == null) {
            return false;
        }
        if ("SMS".equals(channelType)) {
            return MOBILE_PATTERN.matcher(normalized).matches();
        }
        if ("EMAIL".equals(channelType)) {
            return EMAIL_PATTERN.matcher(normalized).matches();
        }
        return false;
    }

    /**
     * 校验接收人格式，不合法时抛出 {@link ErrorCode#BAD_REQUEST}。
     */
    public static void validate(String channelType, String receiver) {
        String normalized = normalize(receiver);
        if (normalized == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "receiver不能为空");
        }
        if ("SMS".equals(channelType) && !MOBILE_PATTERN.matcher(normalized).matches()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "手机号格式不正确: " + normalized);
        }
        if ("EMAIL".equals(channelType) && !EMAIL_PATTERN.matcher(normalized).matches()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "邮箱格式不正确: " + normalized);
        }
    }

    private static String normalize(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
