package com.notifyhub.core.service;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.dto.SmsCallbackReq;
import com.notifyhub.core.model.entity.MsgRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 外部短信异步回执处理服务（V1 同步直写版）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CallbackService {

    private static final String DEFAULT_DELIVERY_FAIL_REASON = "外部通道投递失败";

    private final MsgRecordMapper msgRecordMapper;

    /**
     * 处理外部短信供应商推送的送达/失败回执，更新消息流转状态。
     */
    public void handleSmsCallback(SmsCallbackReq req) {
        String messageId = trimToNull(req.getMessageId());
        String vendorMsgId = trimToNull(req.getVendorMsgId());
        if (messageId == null && vendorMsgId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "messageId和vendorMsgId不能同时为空");
        }

        MsgRecord existing = findRecord(messageId, vendorMsgId);
        if (existing == null) {
            throw new BizException(ErrorCode.MESSAGE_NOT_FOUND);
        }

        if (vendorMsgId != null
                && StringUtils.hasText(existing.getVendorMsgId())
                && !vendorMsgId.equals(existing.getVendorMsgId())) {
            log.warn("回调vendorMsgId与流水记录不一致: messageId={}, recordVendorMsgId={}, callbackVendorMsgId={}",
                    existing.getMessageId(), existing.getVendorMsgId(), vendorMsgId);
        }

        boolean delivered = Boolean.TRUE.equals(req.getDelivered());
        MsgRecord.MsgRecordBuilder updateBuilder = MsgRecord.builder()
                .id(existing.getId())
                .status(delivered ? MsgStatus.DELIVERED : MsgStatus.FAILED);
        if (!StringUtils.hasText(existing.getVendorMsgId()) && vendorMsgId != null) {
            updateBuilder.vendorMsgId(vendorMsgId);
        }
        if (!delivered) {
            updateBuilder.failReason(FailReasonHelper.normalize(req.getFailReason(), DEFAULT_DELIVERY_FAIL_REASON));
        }

        msgRecordMapper.updateById(updateBuilder.build());
    }

    private MsgRecord findRecord(String messageId, String vendorMsgId) {
        if (messageId != null) {
            return msgRecordMapper.selectByMessageId(messageId);
        }
        return msgRecordMapper.selectByVendorMsgId(vendorMsgId);
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }
}
