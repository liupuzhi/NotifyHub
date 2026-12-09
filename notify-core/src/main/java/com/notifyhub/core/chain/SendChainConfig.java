package com.notifyhub.core.chain;

import com.notifyhub.core.chain.handler.BlacklistHandler;
import com.notifyhub.core.chain.handler.IdempotencyHandler;
import com.notifyhub.core.chain.handler.MqDispatchHandler;
import com.notifyhub.core.chain.handler.ParamCheckHandler;
import com.notifyhub.core.chain.handler.SensitiveWordAndBillingHandler;
import com.notifyhub.core.chain.handler.TemplateRenderHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 发送责任链装配：参数校验 → SETNX 防重 → 模板渲染 → 敏感词与计费 → 黑名单 → MQ 投递。
 */
@Configuration
public class SendChainConfig {

    @Bean("sendChainRoot")
    public SendHandler sendChainRoot(ParamCheckHandler paramCheckHandler,
                                     IdempotencyHandler idempotencyHandler,
                                     TemplateRenderHandler templateRenderHandler,
                                     SensitiveWordAndBillingHandler sensitiveWordAndBillingHandler,
                                     BlacklistHandler blacklistHandler,
                                     MqDispatchHandler mqDispatchHandler) {
        paramCheckHandler.next(idempotencyHandler)
                .next(templateRenderHandler)
                .next(sensitiveWordAndBillingHandler)
                .next(blacklistHandler)
                .next(mqDispatchHandler);
        return paramCheckHandler;
    }
}
