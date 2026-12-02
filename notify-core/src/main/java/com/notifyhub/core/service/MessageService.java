package com.notifyhub.core.service;

import com.notifyhub.core.client.VendorClient;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.dto.MessageSendReq;
import com.notifyhub.core.model.dto.MessageSendResp;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.model.entity.MsgTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.UUID;

/**
 * 统一消息发送服务（V1 同步直连版）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MessageService {

    private static final int TEMPLATE_ENABLED_STATUS = 1;
    private static final String CHANNEL_SMS = "SMS";
    private static final String MESSAGE_ID_PREFIX = "MSG_";

    private final MsgTemplateMapper msgTemplateMapper;
    private final MsgRecordMapper msgRecordMapper;
    private final VendorClient vendorClient;

    /**
     * 同步校验模板、渲染文案、落库流水并直连主供应商 VENDOR_A 发送短信。
     */
    public MessageSendResp sendMessage(MessageSendReq req) {
        String bizId = req.getBizId().trim();
        String templateCode = req.getTemplateCode().trim();
        String receiver = req.getReceiver().trim();

        MsgTemplate template = loadAndValidateTemplate(templateCode);
        String renderedContent = TemplateRenderer.render(template.getContent(), req.getParams());

        String messageId = generateMessageId();
        MsgRecord record = MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode(template.getTemplateCode())
                .receiver(receiver)
                .renderedContent(renderedContent)
                .status(MsgStatus.ACCEPTED)
                .build();
        insertInitialRecord(record);

        try {
            String vendorMsgId = vendorClient.sendViaVendorA(messageId, receiver, renderedContent);
            markVendorAccepted(record.getId(), vendorMsgId);
            return new MessageSendResp(messageId, MsgStatus.VENDOR_ACCEPTED);
        } catch (BizException ex) {
            markSendFailed(record.getId(), ex.getMessage());
            throw ex;
        } catch (RuntimeException ex) {
            log.error("调用VENDOR_A发生未预期异常: messageId={}", messageId, ex);
            String reason = FailReasonHelper.normalize(ex.getMessage(), ErrorCode.VENDOR_CALL_FAILED.getMessage());
            markSendFailed(record.getId(), reason);
            throw new BizException(ErrorCode.VENDOR_CALL_FAILED, reason);
        }
    }

    /**
     * 按中台全局消息 ID 查询消息流水详情。
     */
    public MsgRecord getMessageById(String messageId) {
        if (!StringUtils.hasText(messageId)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "messageId不能为空");
        }
        MsgRecord record = msgRecordMapper.selectByMessageId(messageId.trim());
        if (record == null) {
            throw new BizException(ErrorCode.MESSAGE_NOT_FOUND);
        }
        return record;
    }

    private MsgTemplate loadAndValidateTemplate(String templateCode) {
        MsgTemplate template = msgTemplateMapper.selectByTemplateCode(templateCode);
        if (template == null) {
            throw new BizException(ErrorCode.TEMPLATE_NOT_FOUND);
        }
        if (!Integer.valueOf(TEMPLATE_ENABLED_STATUS).equals(template.getStatus())) {
            throw new BizException(ErrorCode.TEMPLATE_DISABLED);
        }
        if (!CHANNEL_SMS.equals(template.getChannelType())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "V1版本暂仅支持SMS渠道模板");
        }
        return template;
    }

    private void insertInitialRecord(MsgRecord record) {
        // V1 故意不提前查重，并发重放直接打穿至 MySQL uk_biz_id 触发 DuplicateKeyException
        try {
            msgRecordMapper.insert(record);
        } catch (DuplicateKeyException ex) {
            log.warn("触发数据库唯一索引冲突(重复bizId): bizId={}", record.getBizId(), ex);
            throw new BizException(ErrorCode.DUPLICATE_BIZ_ID);
        }
    }

    private void markVendorAccepted(Long recordId, String vendorMsgId) {
        MsgRecord toUpdate = MsgRecord.builder()
                .id(recordId)
                .vendorCode(VendorClient.VENDOR_A_CODE)
                .vendorMsgId(vendorMsgId)
                .status(MsgStatus.VENDOR_ACCEPTED)
                .build();
        msgRecordMapper.updateById(toUpdate);
    }

    private void markSendFailed(Long recordId, String reason) {
        String safeReason = FailReasonHelper.normalize(reason, ErrorCode.VENDOR_CALL_FAILED.getMessage());
        try {
            MsgRecord toUpdate = MsgRecord.builder()
                    .id(recordId)
                    .vendorCode(VendorClient.VENDOR_A_CODE)
                    .status(MsgStatus.FAILED)
                    .failReason(safeReason)
                    .build();
            msgRecordMapper.updateById(toUpdate);
        } catch (RuntimeException dbEx) {
            log.error("更新消息失败状态异常: recordId={}", recordId, dbEx);
        }
    }

    private String generateMessageId() {
        return MESSAGE_ID_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }
}
