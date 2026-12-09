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
     * 末次重试失败一步原子落库 40：
     * <ul>
     *   <li>高优短信（scheduleAutoRetry=0）：直接丢弃，不设重投时间、不标人工介入；</li>
     *   <li>低优短信/邮件（scheduleAutoRetry=1）：未达补投上限且未过期时按 {@code requeue_count} 写入阶梯 {@code next_retry_time}。</li>
     * </ul>
     */
    @Update("UPDATE msg_record "
            + "SET status = 40, "
            + "    fail_reason = #{failReason}, "
            + "    error_code = #{errorCode}, "
            + "    manual_review = 0, "
            + "    next_retry_time = CASE "
            + "        WHEN #{scheduleAutoRetry} = 1 "
            + "             AND requeue_count < #{maxAutoRetryCount} "
            + "             AND (expire_time IS NULL OR expire_time >= NOW()) "
            + "        THEN DATE_ADD(NOW(), INTERVAL ("
            + "            CASE requeue_count "
            + "                WHEN 0 THEN #{delay1Seconds} "
            + "                WHEN 1 THEN #{delay2Seconds} "
            + "                ELSE #{delay3Seconds} "
            + "            END"
            + "        ) SECOND) "
            + "        ELSE NULL "
            + "    END "
            + "WHERE message_id = #{messageId} AND status IN (10, 15)")
    int markFailedWithRetrySchedule(@Param("messageId") String messageId,
                                    @Param("failReason") String failReason,
                                    @Param("errorCode") int errorCode,
                                    @Param("scheduleAutoRetry") int scheduleAutoRetry,
                                    @Param("maxAutoRetryCount") int maxAutoRetryCount,
                                    @Param("delay1Seconds") long delay1Seconds,
                                    @Param("delay2Seconds") long delay2Seconds,
                                    @Param("delay3Seconds") long delay3Seconds);

    /**
     * 查询超时滞留在 15 发送中的记录（携带渠道/优先级与重投所需快照）。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 15 AND update_time < DATE_SUB(NOW(), INTERVAL #{timeoutSeconds} SECOND) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectStaleSending(@Param("timeoutSeconds") long timeoutSeconds,
                                       @Param("limit") int limit);

    /**
     * 邮件等无异步回执渠道在 15 卡死后直接原子退回 10 准备后台自动重投。
     */
    @Update("UPDATE msg_record "
            + "SET status = 10, "
            + "    requeue_count = requeue_count + 1, "
            + "    fail_reason = NULL, "
            + "    error_code = NULL, "
            + "    manual_review = 0, "
            + "    next_query_time = NULL, "
            + "    next_retry_time = NULL, "
            + "    update_time = NOW() "
            + "WHERE id = #{id} AND status = 15 "
            + "AND requeue_count = #{expectedRequeueCount} "
            + "AND (expire_time IS NULL OR expire_time >= NOW())")
    int claimSendingForRequeue(@Param("id") Long id,
                               @Param("expectedRequeueCount") int expectedRequeueCount);

    /**
     * 查询需要主动向外部短信供应商反查送达结果的 20 通道已受理记录。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, vendor_code, vendor_msg_id, status, query_count, next_query_time, "
            + "expire_time, requeue_count, create_time "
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
     * 低优 20 主动反查供应商未命中（NOT_FOUND）时，原子退回 10 准备自动重投。
     */
    @Update("UPDATE msg_record "
            + "SET status = 10, "
            + "    requeue_count = requeue_count + 1, "
            + "    fail_reason = NULL, "
            + "    error_code = NULL, "
            + "    manual_review = 0, "
            + "    next_query_time = NULL, "
            + "    next_retry_time = NULL, "
            + "    update_time = NOW() "
            + "WHERE id = #{id} AND status = 20 "
            + "AND requeue_count = #{expectedRequeueCount} "
            + "AND (expire_time IS NULL OR expire_time >= NOW())")
    int claimVendorAcceptedForRequeue(@Param("id") Long id,
                                      @Param("expectedRequeueCount") int expectedRequeueCount);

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
     * 查询超过等待窗口的 45 结果未知记录，准备先主动反查再收敛终态或自动重投。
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
            + "    next_query_time = DATE_ADD(NOW(), INTERVAL #{delaySeconds} SECOND), "
            + "    next_retry_time = NULL "
            + "WHERE id = #{id} AND status = 45")
    int transitionUnknownToVendorAccepted(@Param("id") Long id,
                                          @Param("vendorCode") String vendorCode,
                                          @Param("vendorMsgId") String vendorMsgId,
                                          @Param("delaySeconds") long delaySeconds);

    /**
     * 低优短信/邮件在 45 超时后（反查未受理或依赖供应商幂等/邮件重投语义），原子退回 10 准备自动重投。
     */
    @Update("UPDATE msg_record "
            + "SET status = 10, "
            + "    requeue_count = requeue_count + 1, "
            + "    fail_reason = NULL, "
            + "    error_code = NULL, "
            + "    manual_review = 0, "
            + "    next_query_time = NULL, "
            + "    next_retry_time = NULL, "
            + "    update_time = NOW() "
            + "WHERE id = #{id} AND status = 45 "
            + "AND requeue_count = #{expectedRequeueCount} "
            + "AND (expire_time IS NULL OR expire_time >= NOW())")
    int claimUnknownForRequeue(@Param("id") Long id,
                               @Param("expectedRequeueCount") int expectedRequeueCount);

    /**
     * 查询已到阶梯重投时间的 40 可重试失败记录（仅限 5000/5001/5002，自动排除过期、群发撤回与运营商拒收）。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, error_code, expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 40 "
            + "AND next_retry_time IS NOT NULL "
            + "AND next_retry_time <= NOW() "
            + "AND error_code IN (5000, 5001, 5002) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectFailedDueForAutoRetry(@Param("limit") int limit);

    /**
     * 将到点的 40 可重试失败记录原子退回 10 并递增补投计数，供低优短信与邮件全自动补偿重投。
     */
    @Update("UPDATE msg_record "
            + "SET status = 10, "
            + "    requeue_count = requeue_count + 1, "
            + "    fail_reason = NULL, "
            + "    error_code = NULL, "
            + "    manual_review = 0, "
            + "    next_retry_time = NULL, "
            + "    update_time = NOW() "
            + "WHERE id = #{id} AND status = 40 "
            + "AND requeue_count = #{expectedRequeueCount} "
            + "AND (expire_time IS NULL OR expire_time >= NOW())")
    int claimFailedForAutoRetry(@Param("id") Long id,
                                @Param("expectedRequeueCount") int expectedRequeueCount);
}
