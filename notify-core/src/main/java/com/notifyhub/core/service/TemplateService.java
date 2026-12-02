package com.notifyhub.core.service;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.dto.TemplateCreateReq;
import com.notifyhub.core.model.dto.TemplateUpdateReq;
import com.notifyhub.core.model.entity.MsgTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 消息模板管理服务。
 */
@Service
@RequiredArgsConstructor
public class TemplateService {

    private static final int DEFAULT_ENABLED_STATUS = 1;

    private final MsgTemplateMapper msgTemplateMapper;

    /**
     * 新增消息模板。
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
                .content(req.getContent())
                .status(req.getStatus() != null ? req.getStatus() : DEFAULT_ENABLED_STATUS)
                .build();

        try {
            msgTemplateMapper.insert(template);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.TEMPLATE_ALREADY_EXISTS);
        }
        return msgTemplateMapper.selectById(template.getId());
    }

    /**
     * 按模板编码修改或启停消息模板。
     */
    public MsgTemplate updateTemplate(String templateCode, TemplateUpdateReq req) {
        if (req.getChannelType() == null
                && req.getPriority() == null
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
                .content(req.getContent())
                .status(req.getStatus())
                .build();
        msgTemplateMapper.updateById(toUpdate);
        return msgTemplateMapper.selectById(existing.getId());
    }
}
