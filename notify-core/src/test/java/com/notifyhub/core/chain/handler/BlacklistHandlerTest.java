package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.model.dto.MessageSendReq;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.risk.BlacklistChecker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BlacklistHandlerTest {

    private BlacklistChecker blacklistChecker;

    @BeforeEach
    void setUp() {
        blacklistChecker = mock(BlacklistChecker.class);
    }

    @Test
    void shouldInterceptLowPriorityMessageWhenBlacklisted() {
        when(blacklistChecker.isBlacklisted("SMS", "13800138000")).thenReturn(true);
        BlacklistHandler handler = new BlacklistHandler(blacklistChecker, true);
        AtomicBoolean nextCalled = new AtomicBoolean(false);
        handler.next(recordingHandler(nextCalled));

        SendContext ctx = buildContext("SMS", 2, "13800138000");
        BizException ex = assertThrows(BizException.class, () -> handler.handle(ctx));

        assertEquals(ErrorCode.BLACKLIST_INTERCEPTED.getCode(), ex.getCode());
        assertFalse(nextCalled.get());
    }

    @Test
    void shouldProceedLowPriorityMessageWhenNotBlacklisted() {
        when(blacklistChecker.isBlacklisted("EMAIL", "alice@example.com")).thenReturn(false);
        BlacklistHandler handler = new BlacklistHandler(blacklistChecker, true);
        AtomicBoolean nextCalled = new AtomicBoolean(false);
        handler.next(recordingHandler(nextCalled));

        handler.handle(buildContext("EMAIL", 2, "alice@example.com"));

        assertTrue(nextCalled.get());
        verify(blacklistChecker).isBlacklisted("EMAIL", "alice@example.com");
    }

    @Test
    void shouldSkipHighPriorityMessageWhenConfigured() {
        BlacklistHandler handler = new BlacklistHandler(blacklistChecker, true);
        AtomicBoolean nextCalled = new AtomicBoolean(false);
        handler.next(recordingHandler(nextCalled));

        handler.handle(buildContext("SMS", 1, "13800138000"));

        assertTrue(nextCalled.get());
        verify(blacklistChecker, never()).isBlacklisted(anyString(), anyString());
    }

    @Test
    void shouldInterceptHighPriorityMessageWhenSkipDisabled() {
        when(blacklistChecker.isBlacklisted("SMS", "13800138000")).thenReturn(true);
        BlacklistHandler handler = new BlacklistHandler(blacklistChecker, false);
        AtomicBoolean nextCalled = new AtomicBoolean(false);
        handler.next(recordingHandler(nextCalled));

        BizException ex = assertThrows(BizException.class,
                () -> handler.handle(buildContext("SMS", 1, "13800138000")));

        assertEquals(ErrorCode.BLACKLIST_INTERCEPTED.getCode(), ex.getCode());
        assertFalse(nextCalled.get());
    }

    private SendContext buildContext(String channelType, int priority, String receiver) {
        MessageSendReq req = new MessageSendReq();
        req.setBizId("BIZ_BL_UNIT_1");
        req.setTemplateCode("TPL_BL_UNIT");
        req.setReceiver(receiver);

        SendContext ctx = new SendContext(req);
        ctx.setBizId(req.getBizId());
        ctx.setTemplateCode(req.getTemplateCode());
        ctx.setReceiver(receiver);
        ctx.setTemplate(MsgTemplate.builder()
                .templateCode("TPL_BL_UNIT")
                .channelType(channelType)
                .priority(priority)
                .content("测试文案")
                .status(1)
                .build());
        return ctx;
    }

    private SendHandler recordingHandler(AtomicBoolean called) {
        return new SendHandler() {
            @Override
            protected void doHandle(SendContext context) {
                called.set(true);
            }
        };
    }
}
