package com.notifyhub.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.model.entity.MsgRecord;
import org.apache.ibatis.annotations.Mapper;

/**
 * 消息发送流水明细 Mapper。
 */
@Mapper
public interface MsgRecordMapper extends BaseMapper<MsgRecord> {

    /**
     * 按中台全局唯一消息 ID 查询流水。
     */
    default MsgRecord selectByMessageId(String messageId) {
        return selectOne(Wrappers.<MsgRecord>lambdaQuery()
                .eq(MsgRecord::getMessageId, messageId));
    }

    /**
     * 按供应商外部流水号查询流水。
     */
    default MsgRecord selectByVendorMsgId(String vendorMsgId) {
        return selectOne(Wrappers.<MsgRecord>lambdaQuery()
                .eq(MsgRecord::getVendorMsgId, vendorMsgId));
    }

    /**
     * 按上游业务防重 ID 查询流水。
     */
    default MsgRecord selectByBizId(String bizId) {
        return selectOne(Wrappers.<MsgRecord>lambdaQuery()
                .eq(MsgRecord::getBizId, bizId));
    }
}
