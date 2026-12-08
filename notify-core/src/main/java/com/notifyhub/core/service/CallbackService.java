package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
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
 * 外部短信异步回执处理服务。
 *
 * <p>回执是消息终态的权威来源：无论当前是 20（通道已受理）还是 45（结果未知），
 * 都以回执结果推进到 30/40。</p>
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

        if (Integer.valueOf(MsgStatus.UNKNOWN).equals(existing.getStatus())) {
            log.info("回执确认此前超时的消息: messageId={}, delivered={}",
                    existing.getMessageId(), req.getDelivered());
        }

        boolean delivered = Boolean.TRUE.equals(req.getDelivered());
        // 用显式 set 更新：updateById 会忽略 null 字段，无法清空超时遗留的 fail_reason
        var update = Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, existing.getId())
                .set(MsgRecord::getStatus, delivered ? MsgStatus.DELIVERED : MsgStatus.FAILED)
                .set(MsgRecord::getManualReview, 0)
                .set(MsgRecord::getFailReason, delivered
                        ? null
                        : FailReasonHelper.normalize(req.getFailReason(), DEFAULT_DELIVERY_FAIL_REASON));
        if (!StringUtils.hasText(existing.getVendorMsgId()) && vendorMsgId != null) {
            update.set(MsgRecord::getVendorMsgId, vendorMsgId);
        }
        msgRecordMapper.update(null, update);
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
