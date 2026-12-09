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
        String vendorCode = trimToNull(req.getVendorCode());
        String messageId = trimToNull(req.getMessageId());
        String vendorMsgId = trimToNull(req.getVendorMsgId());
        if (messageId == null && vendorMsgId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "messageId和vendorMsgId不能同时为空");
        }

        MsgRecord existing = findRecord(messageId, vendorMsgId);
        if (existing == null) {
            throw new BizException(ErrorCode.MESSAGE_NOT_FOUND);
        }

        applyDeliveryResult(existing, vendorCode, vendorMsgId,
                Boolean.TRUE.equals(req.getDelivered()), req.getFailReason());
    }

    /**
     * 应用来自供应商异步回调（Push）或主动查单（Pull）的权威投递终态。
     *
     * <p>单向状态机保护：</p>
     * <ul>
     *   <li>{@code 30 已送达} 为不可逆终态，绝不被晚到的失败回调或重复推送覆盖；</li>
     *   <li>确认送达时同步清空遗留的 {@code fail_reason}、{@code error_code}、{@code manual_review}
     *       与 {@code next_query_time}，并按需补填缺失的 {@code vendor_code}/{@code vendor_msg_id}；</li>
     *   <li>确认投递失败时仅推进非终态记录（{@code 10/15/20/45 → 40}），避免覆盖已送达或重复覆写终态失败。</li>
     * </ul>
     *
     * @return {@code true} 表示本次确实推进了数据库状态，{@code false} 表示已被单向保护忽略
     */
    public boolean applyDeliveryResult(MsgRecord existing,
                                       String vendorCode,
                                       String vendorMsgId,
                                       boolean delivered,
                                       String failReason) {
        String normalizedVendorCode = trimToNull(vendorCode);
        String normalizedVendorMsgId = trimToNull(vendorMsgId);

        if (normalizedVendorMsgId != null
                && StringUtils.hasText(existing.getVendorMsgId())
                && !normalizedVendorMsgId.equals(existing.getVendorMsgId())) {
            log.warn("回调vendorMsgId与流水记录不一致: messageId={}, recordVendorMsgId={}, callbackVendorMsgId={}",
                    existing.getMessageId(), existing.getVendorMsgId(), normalizedVendorMsgId);
        }

        if (Integer.valueOf(MsgStatus.DELIVERED).equals(existing.getStatus())) {
            log.info("消息已处于终态送达(30)，忽略重复或乱序投递结果: messageId={}, delivered={}",
                    existing.getMessageId(), delivered);
            return false;
        }
        if (!delivered && Integer.valueOf(MsgStatus.FAILED).equals(existing.getStatus())) {
            log.info("消息已处于终态失败(40)，忽略重复失败投递结果: messageId={}", existing.getMessageId());
            return false;
        }

        if (Integer.valueOf(MsgStatus.UNKNOWN).equals(existing.getStatus())) {
            log.info("投递结果确认此前超时的消息: messageId={}, delivered={}",
                    existing.getMessageId(), delivered);
        }

        // 用显式 set 更新：updateById 会忽略 null 字段，无法清空超时遗留的 fail_reason / error_code
        var update = Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, existing.getId())
                .set(MsgRecord::getStatus, delivered ? MsgStatus.DELIVERED : MsgStatus.FAILED)
                .set(MsgRecord::getManualReview, 0)
                .set(MsgRecord::getNextQueryTime, null)
                .set(MsgRecord::getNextRetryTime, null);

        if (delivered) {
            update.ne(MsgRecord::getStatus, MsgStatus.DELIVERED)
                    .set(MsgRecord::getFailReason, null)
                    .set(MsgRecord::getErrorCode, null);
        } else {
            update.in(MsgRecord::getStatus,
                            MsgStatus.ACCEPTED, MsgStatus.SENDING, MsgStatus.VENDOR_ACCEPTED, MsgStatus.UNKNOWN)
                    .set(MsgRecord::getFailReason,
                            FailReasonHelper.normalize(failReason, DEFAULT_DELIVERY_FAIL_REASON));
        }

        if (!StringUtils.hasText(existing.getVendorCode()) && normalizedVendorCode != null) {
            update.set(MsgRecord::getVendorCode, normalizedVendorCode);
        }
        if (!StringUtils.hasText(existing.getVendorMsgId()) && normalizedVendorMsgId != null) {
            update.set(MsgRecord::getVendorMsgId, normalizedVendorMsgId);
        }
        int affected = msgRecordMapper.update(null, update);
        if (affected == 0) {
            log.info("投递结果更新未生效（并发下状态已先被推进）: messageId={}, delivered={}",
                    existing.getMessageId(), delivered);
            return false;
        }
        return true;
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
