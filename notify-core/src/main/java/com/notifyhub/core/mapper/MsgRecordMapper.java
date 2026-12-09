package com.notifyhub.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.model.entity.MsgRecord;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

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
            + "(message_id, biz_id, template_code, channel_type, priority, receiver, rendered_content, "
            + "status, fail_reason, expire_time) "
            + "VALUES (#{messageId}, #{bizId}, #{templateCode}, #{channelType}, #{priority}, #{receiver}, "
            + "#{renderedContent}, #{status}, #{failReason}, #{expireTime})")
    int insertIgnore(MsgRecord record);

    /**
     * 批量幂等插入流水（用于群发撤回拦截时一次性记录本批剩余失败流水）。
     */
    @Insert("<script>"
            + "INSERT IGNORE INTO msg_record "
            + "(message_id, biz_id, template_code, channel_type, priority, receiver, rendered_content, "
            + "status, fail_reason, expire_time) VALUES "
            + "<foreach collection='records' item='item' separator=','>"
            + "(#{item.messageId}, #{item.bizId}, #{item.templateCode}, #{item.channelType}, #{item.priority}, "
            + "#{item.receiver}, #{item.renderedContent}, #{item.status}, #{item.failReason}, #{item.expireTime})"
            + "</foreach>"
            + "</script>")
    int batchInsertIgnore(@Param("records") List<MsgRecord> records);

    /**
     * 查询已超过有效发送截止时间但仍停留在 10 已受理的记录（使用 MySQL NOW() 防跨机时钟漂移）。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, expire_time "
            + "FROM msg_record "
            + "WHERE status = 10 AND expire_time IS NOT NULL AND expire_time < NOW() "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectExpiredAccepted(@Param("limit") int limit);

    /**
     * 查询超时滞留在 10 已受理且尚未过期的记录，供扫尾补偿重投使用。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 10 "
            + "AND update_time < DATE_SUB(NOW(), INTERVAL #{timeoutSeconds} SECOND) "
            + "AND (expire_time IS NULL OR expire_time >= NOW()) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectStaleAccepted(@Param("timeoutSeconds") long timeoutSeconds,
                                        @Param("limit") int limit);

    /**
     * 原子递增 10 补偿重投次数并刷新更新时间，兼作多实例并发扫尾的 CAS 乐观锁与过期二次校验。
     */
    @Update("UPDATE msg_record "
            + "SET requeue_count = requeue_count + 1, update_time = NOW() "
            + "WHERE id = #{id} AND status = 10 AND requeue_count = #{expectedRequeueCount} "
            + "AND (expire_time IS NULL OR expire_time >= NOW())")
    int claimAcceptedForRequeue(@Param("id") Long id,
                                @Param("expectedRequeueCount") int expectedRequeueCount);

    /**
     * 查询超时滞留在 15 发送中的记录。
     */
    @Select("SELECT id, message_id "
            + "FROM msg_record "
            + "WHERE status = 15 AND update_time < DATE_SUB(NOW(), INTERVAL #{timeoutSeconds} SECOND) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectStaleSending(@Param("timeoutSeconds") long timeoutSeconds,
                                       @Param("limit") int limit);

    /**
     * 查询需要主动向外部短信供应商反查送达结果的 20 通道已受理记录。
     */
    @Select("SELECT id, message_id, template_code, channel_type, vendor_code, vendor_msg_id, "
            + "status, query_count, next_query_time "
            + "FROM msg_record "
            + "WHERE status = 20 AND manual_review = 0 "
            + "AND (channel_type IS NULL OR channel_type = 'SMS') "
            + "AND (vendor_code IS NULL OR vendor_code <> 'EMAIL_MOCK') "
            + "AND ((next_query_time IS NULL AND update_time < DATE_SUB(NOW(), INTERVAL #{timeoutSeconds} SECOND)) "
            + "     OR (next_query_time IS NOT NULL AND next_query_time <= NOW())) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectStaleVendorAcceptedForQuery(@Param("timeoutSeconds") long timeoutSeconds,
                                                      @Param("limit") int limit);

    /**
     * 记录一次未拿到终态的 20 主动反查，按阶梯退避设置下次反查时间。
     */
    @Update("UPDATE msg_record "
            + "SET query_count = query_count + 1, "
            + "    next_query_time = DATE_ADD(NOW(), INTERVAL #{delaySeconds} SECOND) "
            + "WHERE id = #{id} AND status = 20 AND query_count = #{expectedQueryCount}")
    int scheduleNextVendorQuery(@Param("id") Long id,
                                @Param("expectedQueryCount") int expectedQueryCount,
                                @Param("delaySeconds") long delaySeconds);

    /**
     * 查询超过等待窗口的 45 结果未知记录，准备先主动反查再收敛终态。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, vendor_code, vendor_msg_id, status, manual_review, "
            + "expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 45 AND update_time < DATE_SUB(NOW(), INTERVAL #{timeoutSeconds} SECOND) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectExpiredUnknown(@Param("timeoutSeconds") long timeoutSeconds,
                                         @Param("limit") int limit);

    /**
     * 45 主动反查确认供应商已受理（PENDING）：补填外部流水号并转入 20 持续跟踪对账。
     */
    @Update("UPDATE msg_record "
            + "SET status = 20, "
            + "    vendor_code = COALESCE(NULLIF(vendor_code, ''), #{vendorCode}), "
            + "    vendor_msg_id = COALESCE(NULLIF(vendor_msg_id, ''), #{vendorMsgId}), "
            + "    fail_reason = NULL, "
            + "    error_code = NULL, "
            + "    manual_review = 0, "
            + "    next_query_time = DATE_ADD(NOW(), INTERVAL #{delaySeconds} SECOND) "
            + "WHERE id = #{id} AND status = 45")
    int transitionUnknownToVendorAccepted(@Param("id") Long id,
                                          @Param("vendorCode") String vendorCode,
                                          @Param("vendorMsgId") String vendorMsgId,
                                          @Param("delaySeconds") long delaySeconds);

    /**
     * 45 主动反查确认供应商未受理（NOT_FOUND）且消息未过期：原子退回 10 准备补偿重投。
     */
    @Update("UPDATE msg_record "
            + "SET status = 10, "
            + "    requeue_count = requeue_count + 1, "
            + "    fail_reason = NULL, "
            + "    error_code = NULL, "
            + "    manual_review = 0, "
            + "    next_query_time = NULL, "
            + "    update_time = NOW() "
            + "WHERE id = #{id} AND status = 45 "
            + "AND requeue_count = #{expectedRequeueCount} "
            + "AND expire_time IS NOT NULL AND expire_time >= NOW()")
    int claimUnknownForRequeue(@Param("id") Long id,
                               @Param("expectedRequeueCount") int expectedRequeueCount);
}
