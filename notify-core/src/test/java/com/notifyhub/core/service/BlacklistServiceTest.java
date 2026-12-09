package com.notifyhub.core.service;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.model.dto.BlacklistAddReq;
import com.notifyhub.core.model.dto.BlacklistResp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BlacklistServiceTest {

    private StringRedisTemplate stringRedisTemplate;
    private SetOperations<String, String> setOperations;
    private BlacklistService blacklistService;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        stringRedisTemplate = mock(StringRedisTemplate.class);
        setOperations = mock(SetOperations.class);
        when(stringRedisTemplate.opsForSet()).thenReturn(setOperations);
        blacklistService = new BlacklistService(stringRedisTemplate);
    }

    @Test
    void shouldDefaultToSmsChannelAndBeIdempotentOnDuplicateAdd() {
        String key = RedisKeys.blacklistKey("SMS");
        when(setOperations.add(key, "13800138000")).thenReturn(1L).thenReturn(0L);

        BlacklistAddReq req = new BlacklistAddReq();
        req.setReceiver(" 13800138000 ");

        BlacklistResp first = blacklistService.addToBlacklist(req);
        assertEquals("SMS", first.getChannelType());
        assertEquals("13800138000", first.getReceiver());
        assertTrue(first.isBlacklisted());
        assertTrue(first.isChanged());

        BlacklistResp second = blacklistService.addToBlacklist(req);
        assertEquals("SMS", second.getChannelType());
        assertTrue(second.isBlacklisted());
        assertFalse(second.isChanged());
    }

    @Test
    void shouldNormalizeEmailChannelAndAddToEmailSet() {
        String key = RedisKeys.blacklistKey("EMAIL");
        when(setOperations.add(key, "user@example.com")).thenReturn(1L);

        BlacklistAddReq req = new BlacklistAddReq();
        req.setChannelType(" email ");
        req.setReceiver(" user@example.com ");

        BlacklistResp resp = blacklistService.addToBlacklist(req);
        assertEquals("EMAIL", resp.getChannelType());
        assertEquals("user@example.com", resp.getReceiver());
        assertTrue(resp.isBlacklisted());
        assertTrue(resp.isChanged());
        verify(setOperations).add(key, "user@example.com");
    }

    @Test
    void shouldRejectInvalidChannelOrMalformedReceiver() {
        BlacklistAddReq badChannel = new BlacklistAddReq();
        badChannel.setChannelType("WECHAT");
        badChannel.setReceiver("13800138000");
        BizException channelEx = assertThrows(BizException.class, () -> blacklistService.addToBlacklist(badChannel));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), channelEx.getCode());

        BlacklistAddReq badPhone = new BlacklistAddReq();
        badPhone.setReceiver("not-a-phone");
        BizException phoneEx = assertThrows(BizException.class, () -> blacklistService.addToBlacklist(badPhone));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), phoneEx.getCode());

        BlacklistAddReq badEmail = new BlacklistAddReq();
        badEmail.setChannelType("EMAIL");
        badEmail.setReceiver("13800138000");
        BizException emailEx = assertThrows(BizException.class, () -> blacklistService.addToBlacklist(badEmail));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), emailEx.getCode());

        verify(setOperations, never()).add(anyString(), any());
    }

    @Test
    void shouldThrowSystemErrorWhenRedisAddFails() {
        when(setOperations.add(RedisKeys.blacklistKey("SMS"), "13800138000"))
                .thenThrow(new RuntimeException("redis unavailable"));

        BlacklistAddReq req = new BlacklistAddReq();
        req.setReceiver("13800138000");

        BizException ex = assertThrows(BizException.class, () -> blacklistService.addToBlacklist(req));
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), ex.getCode());
    }

    @Test
    void shouldRemoveFromDefaultSmsBlacklistAndBeIdempotent() {
        String key = RedisKeys.blacklistKey("SMS");
        when(setOperations.remove(key, "13800138000")).thenReturn(1L).thenReturn(0L);

        BlacklistResp first = blacklistService.removeFromBlacklist(" 13800138000 ", null);
        assertEquals("SMS", first.getChannelType());
        assertEquals("13800138000", first.getReceiver());
        assertFalse(first.isBlacklisted());
        assertTrue(first.isChanged());

        BlacklistResp second = blacklistService.removeFromBlacklist("13800138000", "SMS");
        assertFalse(second.isBlacklisted());
        assertFalse(second.isChanged());
    }

    @Test
    void shouldNormalizeEmailChannelAndRejectInvalidParamsOnRemove() {
        String key = RedisKeys.blacklistKey("EMAIL");
        when(setOperations.remove(key, "user@example.com")).thenReturn(1L);

        BlacklistResp resp = blacklistService.removeFromBlacklist(" user@example.com ", " email ");
        assertEquals("EMAIL", resp.getChannelType());
        assertEquals("user@example.com", resp.getReceiver());
        assertFalse(resp.isBlacklisted());
        assertTrue(resp.isChanged());
        verify(setOperations).remove(key, "user@example.com");

        BizException blankEx = assertThrows(BizException.class,
                () -> blacklistService.removeFromBlacklist("   ", "SMS"));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), blankEx.getCode());

        BizException badPhoneEx = assertThrows(BizException.class,
                () -> blacklistService.removeFromBlacklist("not-a-phone", "SMS"));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), badPhoneEx.getCode());

        BizException badChannelEx = assertThrows(BizException.class,
                () -> blacklistService.removeFromBlacklist("13800138000", "WECHAT"));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), badChannelEx.getCode());
    }

    @Test
    void shouldThrowSystemErrorWhenRedisRemoveFails() {
        when(setOperations.remove(RedisKeys.blacklistKey("SMS"), "13800138000"))
                .thenThrow(new RuntimeException("redis unavailable"));

        BizException ex = assertThrows(BizException.class,
                () -> blacklistService.removeFromBlacklist("13800138000", "SMS"));
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), ex.getCode());
    }
}
