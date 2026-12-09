package com.notifyhub.core.service;

import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.dto.TemplateCreateReq;
import com.notifyhub.core.model.dto.TemplateUpdateReq;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.TemplateRefreshEvent;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TemplateServiceTest {

    private MsgTemplateMapper msgTemplateMapper;
    private TemplateCacheService templateCacheService;
    private RocketMQTemplate rocketMQTemplate;
    private TemplateService templateService;

    @BeforeEach
    void setUp() {
        msgTemplateMapper = mock(MsgTemplateMapper.class);
        templateCacheService = mock(TemplateCacheService.class);
        rocketMQTemplate = mock(RocketMQTemplate.class);
        templateService = new TemplateService(msgTemplateMapper, templateCacheService, rocketMQTemplate);

        SendResult ok = new SendResult();
        ok.setSendStatus(SendStatus.SEND_OK);
        when(rocketMQTemplate.syncSend(eq(MqTopics.TEMPLATE_REFRESH), any(Object.class))).thenReturn(ok);
    }

    @Test
    void shouldRefreshCacheAndBroadcastOnUpdate() {
        MsgTemplate existing = MsgTemplate.builder()
                .id(10L).templateCode("SMS_LOGIN_OTP").channelType("SMS").priority(1)
                .content("旧文案 ${code}").status(1).build();
        MsgTemplate updated = MsgTemplate.builder()
                .id(10L).templateCode("SMS_LOGIN_OTP").channelType("SMS").priority(1)
                .content("新文案 ${code}").status(1).build();
        when(msgTemplateMapper.selectByTemplateCode("SMS_LOGIN_OTP")).thenReturn(existing);
        when(msgTemplateMapper.selectById(10L)).thenReturn(updated);

        TemplateUpdateReq req = new TemplateUpdateReq();
        req.setContent("新文案 ${code}");
        MsgTemplate result = templateService.updateTemplate("SMS_LOGIN_OTP", req);

        assertEquals("新文案 ${code}", result.getContent());
        verify(templateCacheService).refreshAfterDbWrite(updated);
        ArgumentCaptor<TemplateRefreshEvent> eventCaptor = ArgumentCaptor.forClass(TemplateRefreshEvent.class);
        verify(rocketMQTemplate).syncSend(eq(MqTopics.TEMPLATE_REFRESH), eventCaptor.capture());
        assertEquals("SMS_LOGIN_OTP", eventCaptor.getValue().getTemplateCode());
        assertNotNull(eventCaptor.getValue().getUpdatedAt());
    }

    @Test
    void shouldRefreshCacheAndBroadcastOnCreateAndSurviveBroadcastError() {
        when(msgTemplateMapper.selectByTemplateCode("SMS_NEW_1")).thenReturn(null);
        when(msgTemplateMapper.insert(any(MsgTemplate.class))).thenAnswer(inv -> {
            MsgTemplate t = inv.getArgument(0);
            t.setId(20L);
            return 1;
        });
        MsgTemplate created = MsgTemplate.builder()
                .id(20L).templateCode("SMS_NEW_1").channelType("SMS").priority(2)
                .content("新模板").status(1).build();
        when(msgTemplateMapper.selectById(20L)).thenReturn(created);
        when(rocketMQTemplate.syncSend(eq(MqTopics.TEMPLATE_REFRESH), any(Object.class)))
                .thenThrow(new RuntimeException("broker timeout"));

        TemplateCreateReq req = new TemplateCreateReq();
        req.setTemplateCode("SMS_NEW_1");
        req.setChannelType("SMS");
        req.setPriority(2);
        req.setContent("新模板");

        // 广播失败不应导致创建模板失败（Redis L2 已刷新，远端由 L1 TTL 兜底）
        MsgTemplate result = templateService.createTemplate(req);
        assertEquals("SMS_NEW_1", result.getTemplateCode());
        verify(templateCacheService).refreshAfterDbWrite(created);
    }
}
