package com.notifyhub.core.service;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TemplateRendererTest {

    @Test
    void shouldRenderMultiplePlaceholdersIncludingSpecialCharacters() {
        String template = "用户${user}订单金额${amount}，验证码${code}。";
        Map<String, Object> params = Map.of(
                "user", "Alice",
                "amount", "$99\\off",
                "code", 123456
        );

        String rendered = TemplateRenderer.render(template, params);
        assertEquals("用户Alice订单金额$99\\off，验证码123456。", rendered);
    }

    @Test
    void shouldRenderTemplateWithoutPlaceholdersWhenParamsIsNull() {
        String rendered = TemplateRenderer.render("系统将于今晚维护。", null);
        assertEquals("系统将于今晚维护。", rendered);
    }

    @Test
    void shouldAllowEmptyStringParamValue() {
        String rendered = TemplateRenderer.render("备注：${remark}", Map.of("remark", ""));
        assertEquals("备注：", rendered);
    }

    @Test
    void shouldRejectMissingOrNullVariable() {
        BizException missingParamsEx = assertThrows(BizException.class,
                () -> TemplateRenderer.render("验证码：${code}", null));
        assertEquals(ErrorCode.TEMPLATE_VAR_MISSING.getCode(), missingParamsEx.getCode());

        Map<String, Object> nullValueParams = new HashMap<>();
        nullValueParams.put("code", null);
        BizException nullValueEx = assertThrows(BizException.class,
                () -> TemplateRenderer.render("验证码：${code}", nullValueParams));
        assertEquals(ErrorCode.TEMPLATE_VAR_MISSING.getCode(), nullValueEx.getCode());

        BizException emptyVarEx = assertThrows(BizException.class,
                () -> TemplateRenderer.render("验证码：${}", Map.of("code", "1234")));
        assertEquals(ErrorCode.TEMPLATE_VAR_MISSING.getCode(), emptyVarEx.getCode());
    }

    @Test
    void shouldDetectUnresolvedPlaceholder() {
        assertTrue(TemplateRenderer.containsUnresolvedPlaceholder("残留 ${code} 占位符"));
        assertFalse(TemplateRenderer.containsUnresolvedPlaceholder("全部替换完成 123456"));
        assertFalse(TemplateRenderer.containsUnresolvedPlaceholder(null));
    }

    @Test
    void shouldRejectNonScalarParamOrExcessiveLength() {
        BizException nonScalarEx = assertThrows(BizException.class,
                () -> TemplateRenderer.render("内容：${items}", Map.of("items", List.of("a", "b"))));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), nonScalarEx.getCode());

        String longText = "a".repeat(TemplateRenderer.MAX_RENDERED_LENGTH + 1);
        BizException tooLongEx = assertThrows(BizException.class,
                () -> TemplateRenderer.render("${text}", Map.of("text", longText)));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), tooLongEx.getCode());
    }
}
