package com.notifyhub.core.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.mq.TemplateRefreshEvent;
import com.notifyhub.core.service.TemplateCacheService;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class TemplateRefreshConsumerTest {

    private TemplateCacheService templateCacheService;
    private ObjectMapper objectMapper;
    private TemplateRefreshConsumer consumer;

    @BeforeEach
    void setUp() {
        templateCacheService = mock(TemplateCacheService.class);
        objectMapper = new ObjectMapper();
        consumer = new TemplateRefreshConsumer(templateCacheService, objectMapper);
    }

    @Test
    void shouldInvalidateLocalCacheWhenRefreshBroadcastReceived() throws Exception {
        TemplateRefreshEvent event = TemplateRefreshEvent.builder()
                .templateCode("SMS_LOGIN_OTP")
                .updatedAt("2026-12-09T17:10:00")
                .build();
        MessageExt message = new MessageExt();
        message.setMsgId("MSG_TPL_BC_1");
        message.setBody(objectMapper.writeValueAsBytes(event));

        consumer.onMessage(message);

        verify(templateCacheService).invalidateLocal("SMS_LOGIN_OTP");
    }

    @Test
    void shouldIgnoreMalformedOrBlankBroadcastSafely() {
        MessageExt malformed = new MessageExt();
        malformed.setMsgId("MSG_TPL_BAD");
        malformed.setBody("not-json".getBytes(StandardCharsets.UTF_8));
        assertDoesNotThrow(() -> consumer.onMessage(malformed));

        MessageExt blank = new MessageExt();
        blank.setMsgId("MSG_TPL_BLANK");
        blank.setBody("{\"templateCode\":\"  \"}".getBytes(StandardCharsets.UTF_8));
        assertDoesNotThrow(() -> consumer.onMessage(blank));

        verify(templateCacheService, never()).invalidateLocal(anyString());
    }
}
