package com.notifyhub.mock.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.mock.model.IdempotencyStatus;
import com.notifyhub.mock.model.entity.VendorIdempotency;
import org.apache.ibatis.annotations.Mapper;

/**
 * 供应商侧业务幂等 Mapper。
 *
 * <p>所有写操作都带 {@code status = IN_FLIGHT} 条件，保证只有仍处于「发送中」的记录才能被推进或释放。</p>
 */
@Mapper
public interface VendorIdempotencyMapper extends BaseMapper<VendorIdempotency> {

    /**
     * 按幂等键（供应商编码 + 消息ID）查询记录。
     */
    default VendorIdempotency selectByKey(String vendorCode, String messageId) {
        return selectOne(Wrappers.<VendorIdempotency>lambdaQuery()
                .eq(VendorIdempotency::getVendorCode, vendorCode)
                .eq(VendorIdempotency::getMessageId, messageId));
    }

    /**
     * 发送成功后回填外部流水号并置为已受理，仅当记录仍处于发送中时生效。
     */
    default int markSucceeded(String vendorCode, String messageId, String vendorMsgId) {
        VendorIdempotency update = VendorIdempotency.builder()
                .status(IdempotencyStatus.SUCCEEDED)
                .vendorMsgId(vendorMsgId)
                .build();
        return update(update, Wrappers.<VendorIdempotency>lambdaUpdate()
                .eq(VendorIdempotency::getVendorCode, vendorCode)
                .eq(VendorIdempotency::getMessageId, messageId)
                .eq(VendorIdempotency::getStatus, IdempotencyStatus.IN_FLIGHT));
    }

    /**
     * 发送失败时释放抢占，仅当记录仍处于发送中时生效，避免误删已成功的记录。
     */
    default int release(String vendorCode, String messageId) {
        return delete(Wrappers.<VendorIdempotency>lambdaQuery()
                .eq(VendorIdempotency::getVendorCode, vendorCode)
                .eq(VendorIdempotency::getMessageId, messageId)
                .eq(VendorIdempotency::getStatus, IdempotencyStatus.IN_FLIGHT));
    }
}
