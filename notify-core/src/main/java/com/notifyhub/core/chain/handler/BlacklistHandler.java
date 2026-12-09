package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.risk.BlacklistChecker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 节点 4：基于 Redis Set 的渠道黑名单过滤（Key: {@code notify:blacklist:{channelType}}）。
 *
 * <p>低优消息命中黑名单直接抛出 {@link ErrorCode#BLACKLIST_INTERCEPTED} 拒绝入队（不写 {@code msg_record}，
 * 与敏感词/计费护栏口径一致，避免占用 {@code uk_biz_id} 影响用户解封后重试）；
 * 高优消息（{@code priority = 1}，如登录验证码）默认按配置允许跳过黑名单。</p>
 */
@Slf4j
@Component
public class BlacklistHandler extends SendHandler {

    private static final int HIGH_PRIORITY = 1;

    private final BlacklistChecker blacklistChecker;
    private final boolean skipHighPriority;

    public BlacklistHandler(
            BlacklistChecker blacklistChecker,
            @Value("${notify.blacklist.skip-high-priority:true}") boolean skipHighPriority) {
        this.blacklistChecker = blacklistChecker;
        this.skipHighPriority = skipHighPriority;
    }

    @Override
    protected void doHandle(SendContext context) {
        if (skipHighPriority && Integer.valueOf(HIGH_PRIORITY).equals(context.getPriority())) {
            proceed(context);
            return;
        }

        String channelType = context.getChannelType();
        String receiver = context.getReceiver();
        if (blacklistChecker.isBlacklisted(channelType, receiver)) {
            log.info("命中渠道黑名单拦截: bizId={}, templateCode={}, channelType={}, receiver={}",
                    context.getBizId(), context.getTemplateCode(), channelType, receiver);
            throw new BizException(ErrorCode.BLACKLIST_INTERCEPTED,
                    "接收人命中 " + channelType + " 渠道黑名单");
        }

        proceed(context);
    }
}
