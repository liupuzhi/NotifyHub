package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.risk.SensitiveWordFilter;
import com.notifyhub.core.risk.SmsBillingCalculator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 节点 3：DFA 敏感词过滤 + 短信拆分计费预估护栏。
 */
@Component
@RequiredArgsConstructor
public class SensitiveWordAndBillingHandler extends SendHandler {

    private static final String CHANNEL_SMS = "SMS";

    private final SensitiveWordFilter sensitiveWordFilter;
    private final SmsBillingCalculator smsBillingCalculator;

    @Override
    protected void doHandle(SendContext context) {
        String content = context.getRenderedContent();

        String hitWord = sensitiveWordFilter.firstHit(content);
        if (hitWord != null) {
            throw new BizException(ErrorCode.SENSITIVE_WORD_INTERCEPTED, "触发敏感词拦截: " + hitWord);
        }

        if (CHANNEL_SMS.equals(context.getChannelType())) {
            int segments = smsBillingCalculator.estimateSegments(content);
            if (smsBillingCalculator.exceedsLimit(segments)) {
                throw new BizException(ErrorCode.SMS_BILLING_LIMIT_EXCEEDED,
                        "短信预计计费条数 " + segments + " 超出上限 " + smsBillingCalculator.getMaxSegments());
            }
            context.setSmsSegments(segments);
        }

        proceed(context);
    }
}
