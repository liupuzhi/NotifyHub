package com.notifyhub.core.service;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模板 ${key} 占位符渲染工具。
 */
public final class TemplateRenderer {

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\$\\{([^{}]*)\\}");
    public static final int MAX_RENDERED_LENGTH = 1024;

    private TemplateRenderer() {
    }

    /**
     * 判断文本中是否仍残留 ${...} 形式的未替换占位符。
     */
    public static boolean containsUnresolvedPlaceholder(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return PLACEHOLDER_PATTERN.matcher(text).find();
    }

    /**
     * 渲染模板中的 ${key} 占位符并校验无缺失变量及长度限制。
     */
    public static String render(String templateContent, Map<String, Object> params) {
        if (templateContent == null) {
            return "";
        }

        Matcher matcher = PLACEHOLDER_PATTERN.matcher(templateContent);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            if (key.isBlank()) {
                throw new BizException(ErrorCode.TEMPLATE_VAR_MISSING, "模板存在空占位符变量名");
            }
            if (params == null || !params.containsKey(key) || params.get(key) == null) {
                throw new BizException(ErrorCode.TEMPLATE_VAR_MISSING, "模板占位符参数缺失: " + key);
            }
            Object value = params.get(key);
            if (value instanceof Map || value instanceof Iterable) {
                throw new BizException(ErrorCode.BAD_REQUEST, "模板参数值必须为标量类型: " + key);
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(String.valueOf(value)));
        }
        matcher.appendTail(sb);

        String rendered = sb.toString();
        if (rendered.length() > MAX_RENDERED_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "渲染后消息内容长度不能超过" + MAX_RENDERED_LENGTH);
        }
        return rendered;
    }
}
