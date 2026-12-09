package com.notifyhub.mock.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.mock.model.DeliveryStatus;
import com.notifyhub.mock.model.IdempotencyStatus;
import com.notifyhub.mock.model.entity.VendorIdempotency;
import org.apache.ibatis.annotations.Mapper;

/**
 * 供应商侧业务幂等 Mapper。
 *
 * <p>所有写操作都带状态条件，保证幂等抢占与送达终态均按单向状态机安全推进。</p>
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
     * 持久化最终送达结果，仅在仍为待投递态时推进，供中台错过异步回执时主动查单对账。
     */
    default int markDeliveryResult(String vendorCode, String messageId, int deliveryStatus, String failReason) {
        return update(null, Wrappers.<VendorIdempotency>lambdaUpdate()
                .eq(VendorIdempotency::getVendorCode, vendorCode)
                .eq(VendorIdempotency::getMessageId, messageId)
                .eq(VendorIdempotency::getDeliveryStatus, DeliveryStatus.PENDING)
                .set(VendorIdempotency::getDeliveryStatus, deliveryStatus)
                .set(VendorIdempotency::getFailReason, failReason));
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
