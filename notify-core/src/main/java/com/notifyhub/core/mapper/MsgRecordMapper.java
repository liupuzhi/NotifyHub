package com.notifyhub.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.model.entity.MsgRecord;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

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

    /**
     * 幂等插入单条初始流水（重复 message_id / biz_id 时静默忽略，供群发批消息消费使用）。
     */
    @Insert("INSERT IGNORE INTO msg_record "
            + "(message_id, biz_id, template_code, receiver, rendered_content, status, fail_reason) "
            + "VALUES (#{messageId}, #{bizId}, #{templateCode}, #{receiver}, #{renderedContent}, #{status}, #{failReason})")
    int insertIgnore(MsgRecord record);

    /**
     * 批量幂等插入流水（用于群发撤回拦截时一次性记录本批剩余失败流水）。
     */
    @Insert("<script>"
            + "INSERT IGNORE INTO msg_record "
            + "(message_id, biz_id, template_code, receiver, rendered_content, status, fail_reason) VALUES "
            + "<foreach collection='records' item='item' separator=','>"
            + "(#{item.messageId}, #{item.bizId}, #{item.templateCode}, #{item.receiver}, "
            + "#{item.renderedContent}, #{item.status}, #{item.failReason})"
            + "</foreach>"
            + "</script>")
    int batchInsertIgnore(@Param("records") List<MsgRecord> records);
}
