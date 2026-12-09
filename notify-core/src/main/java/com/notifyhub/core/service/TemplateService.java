package com.notifyhub.core.service;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.dto.TemplateCreateReq;
import com.notifyhub.core.model.dto.TemplateUpdateReq;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.TemplateRefreshEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 消息模板管理服务（写库后同步刷新 Redis L2 并通过 RocketMQ 广播失效全集群 Caffeine L1）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TemplateService {

    private static final int DEFAULT_ENABLED_STATUS = 1;

    private final MsgTemplateMapper msgTemplateMapper;
    private final TemplateCacheService templateCacheService;
    private final RocketMQTemplate rocketMQTemplate;

    /**
     * 新增消息模板，同步预热 Redis L2 并广播失效可能存在的空值防穿透缓存。
     */
    public MsgTemplate createTemplate(TemplateCreateReq req) {
        String templateCode = req.getTemplateCode().trim();
        if (msgTemplateMapper.selectByTemplateCode(templateCode) != null) {
            throw new BizException(ErrorCode.TEMPLATE_ALREADY_EXISTS);
        }

        MsgTemplate template = MsgTemplate.builder()
                .templateCode(templateCode)
                .channelType(req.getChannelType())
                .priority(req.getPriority())
                .ttlSeconds(req.getTtlSeconds())
                .content(req.getContent())
                .status(req.getStatus() != null ? req.getStatus() : DEFAULT_ENABLED_STATUS)
                .build();

        try {
            msgTemplateMapper.insert(template);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.TEMPLATE_ALREADY_EXISTS);
        }
        MsgTemplate created = msgTemplateMapper.selectById(template.getId());
        syncCacheAndBroadcast(created);
        return created;
    }

    /**
     * 按模板编码修改或启停消息模板，更新 DB 与 Redis 后广播失效各节点本地 Caffeine 缓存。
     */
    public MsgTemplate updateTemplate(String templateCode, TemplateUpdateReq req) {
        if (req.getChannelType() == null
                && req.getPriority() == null
                && req.getTtlSeconds() == null
                && req.getContent() == null
                && req.getStatus() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "至少提供一个需要修改的字段");
        }

        MsgTemplate existing = msgTemplateMapper.selectByTemplateCode(templateCode.trim());
        if (existing == null) {
            throw new BizException(ErrorCode.TEMPLATE_NOT_FOUND);
        }

        // 仅填充待更新字段，保留 updateTime 为 null 让数据库自动刷新更新时间
        MsgTemplate toUpdate = MsgTemplate.builder()
                .id(existing.getId())
                .channelType(req.getChannelType())
                .priority(req.getPriority())
                .ttlSeconds(req.getTtlSeconds())
                .content(req.getContent())
                .status(req.getStatus())
                .build();
        msgTemplateMapper.updateById(toUpdate);
        MsgTemplate updated = msgTemplateMapper.selectById(existing.getId());
        syncCacheAndBroadcast(updated);
        return updated;
    }

    private void syncCacheAndBroadcast(MsgTemplate template) {
        if (template == null) {
            return;
        }
        // 先更新 Redis L2 并失效本机 L1，再发广播，确保远端节点失效 L1 后回源 Redis 直接命中新版
        templateCacheService.refreshAfterDbWrite(template);
        sendRefreshBroadcast(template.getTemplateCode());
    }

    private void sendRefreshBroadcast(String templateCode) {
        TemplateRefreshEvent event = TemplateRefreshEvent.builder()
                .templateCode(templateCode)
                .updatedAt(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                .build();
        try {
            SendResult sendResult = rocketMQTemplate.syncSend(MqTopics.TEMPLATE_REFRESH, event);
            if (sendResult != null && sendResult.getSendStatus() == SendStatus.SEND_OK) {
                log.info("模板热更新广播投递成功: templateCode={}, msgId={}",
                        templateCode, sendResult.getMsgId());
                return;
            }
            String status = sendResult == null ? "null" : String.valueOf(sendResult.getSendStatus());
            log.error("[ALERT] 模板热更新广播投递状态异常，远端节点将由本地缓存 TTL 过期后回源 Redis 收敛: "
                            + "templateCode={}, sendStatus={}",
                    templateCode, status);
        } catch (RuntimeException ex) {
            log.error("[ALERT] 模板热更新广播投递失败，远端节点将由本地缓存 TTL 过期后回源 Redis 收敛: "
                            + "templateCode={}, error={}",
                    templateCode, ex.getMessage(), ex);
        }
    }
}
