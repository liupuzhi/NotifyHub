package com.notifyhub.core.service;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.dto.TemplateCreateReq;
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
}
