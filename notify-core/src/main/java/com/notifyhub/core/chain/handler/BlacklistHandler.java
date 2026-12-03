package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import org.springframework.stereotype.Component;

/**
 * 节点 4：黑名单过滤（V2 占位，V3 接入 Redis Set 后实现真实拦截）。
 */
@Component
public class BlacklistHandler extends SendHandler {

    @Override
    protected void doHandle(SendContext context) {
        proceed(context);
    }
}
