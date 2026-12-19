package com.notifyhub.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.admin.dto.DashboardTrendPoint;
import com.notifyhub.core.admin.dto.MsgRecordSummaryRow;
import com.notifyhub.core.admin.dto.TaskConvergenceRow;
import com.notifyhub.core.model.entity.MsgRecord;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 消息发送流水明细 Mapper。
 */
@Mapper
public interface MsgRecordMapper extends BaseMapper<MsgRecord> {

    /**
     * 读取数据库当前时间（统一时间基准，防应用节点与 DB 之间跨机时钟漂移）。
     */
    @Select("SELECT NOW()")
    LocalDateTime selectDbNow();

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
     * 查询已超过有效发送截止时间（{@code expire_time <= NOW()}）但仍停留在 10 已受理的记录。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, expire_time "
            + "FROM msg_record "
            + "WHERE status = 10 AND expire_time IS NOT NULL AND expire_time <= NOW() "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectExpiredAccepted(@Param("limit") int limit);

    /**
     * 查询超时滞留在 10 已受理且尚未过期的记录，供本地扫尾处理。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, vendor_code, expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 10 "
            + "AND update_time < DATE_SUB(NOW(), INTERVAL #{timeoutSeconds} SECOND) "
            + "AND (expire_time IS NULL OR expire_time > NOW()) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectStaleAccepted(@Param("timeoutSeconds") long timeoutSeconds,
                                        @Param("limit") int limit);

    /**
     * 末次重试失败一步原子落库 40：
     * <ul>
     *   <li>高优短信（scheduleAutoRetry=0）：直接丢弃，不设重投时间；</li>
     *   <li>低优短信/邮件（scheduleAutoRetry=1）：未达补投上限且未过期时按 {@code requeue_count} 写入阶梯 {@code next_retry_time}。</li>
     * </ul>
     */
    @Update("UPDATE msg_record "
            + "SET status = 40, "
            + "    fail_reason = #{failReason}, "
            + "    error_code = #{errorCode}, "
            + "    next_retry_time = CASE "
            + "        WHEN #{scheduleAutoRetry} = 1 "
            + "             AND requeue_count < #{maxAutoRetryCount} "
            + "             AND (expire_time IS NULL OR expire_time > NOW()) "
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
     * 消费端调用供应商超时时落库 45 结果未知：写入 5003 错误码、记录触发超时的供应商编码并排入首次主动查单时间。
     */
    @Update("UPDATE msg_record "
            + "SET status = 45, "
            + "    vendor_code = COALESCE(NULLIF(#{vendorCode}, ''), vendor_code), "
            + "    error_code = #{errorCode}, "
            + "    fail_reason = #{failReason}, "
            + "    query_count = 0, "
            + "    next_query_time = DATE_ADD(NOW(), INTERVAL #{initialQueryDelaySeconds} SECOND), "
            + "    next_retry_time = NULL "
            + "WHERE message_id = #{messageId} AND status IN (10, 15)")
    int markUnknownWithQueryDelay(@Param("messageId") String messageId,
                                  @Param("vendorCode") String vendorCode,
                                  @Param("errorCode") int errorCode,
                                  @Param("failReason") String failReason,
                                  @Param("initialQueryDelaySeconds") long initialQueryDelaySeconds);

    /**
     * 查询超时滞留在 15 发送中的记录。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, vendor_code, expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 15 AND update_time < DATE_SUB(NOW(), INTERVAL #{timeoutSeconds} SECOND) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectStaleSending(@Param("timeoutSeconds") long timeoutSeconds,
                                       @Param("limit") int limit);

    /**
     * 将 15 发送中卡死的短信记录转入 45 结果未知，并写入 {@code next_query_time = NOW()} 供对账线程立即首查。
     */
    @Update("UPDATE msg_record "
            + "SET status = 45, "
            + "    error_code = #{errorCode}, "
            + "    fail_reason = #{failReason}, "
            + "    query_count = 0, "
            + "    next_query_time = NOW(), "
            + "    next_retry_time = NULL "
            + "WHERE id = #{id} AND status = 15")
    int markSendingAsUnknownForReconcile(@Param("id") Long id,
                                         @Param("errorCode") int errorCode,
                                         @Param("failReason") String failReason);

    /**
     * 查询极端情况下停留在 45 结果未知的邮件记录（无外部查单接口，由本地扫尾直接走补偿策略）。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, vendor_code, expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 45 "
            + "AND (channel_type = 'EMAIL' OR vendor_code = 'EMAIL_MOCK') "
            + "AND ((next_query_time IS NOT NULL AND next_query_time <= NOW()) "
            + "     OR (next_query_time IS NULL AND update_time < DATE_SUB(NOW(), INTERVAL #{delaySeconds} SECOND))) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectEmailUnknownForCompensation(@Param("delaySeconds") long delaySeconds,
                                                      @Param("limit") int limit);

    /**
     * 查询需要主动向外部短信供应商反查送达结果的 20 通道已受理记录。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, vendor_code, vendor_msg_id, status, query_count, next_query_time, "
            + "expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 20 "
            + "AND (channel_type IS NULL OR channel_type = 'SMS') "
            + "AND (vendor_code IS NULL OR vendor_code <> 'EMAIL_MOCK') "
            + "AND ((next_query_time IS NOT NULL AND next_query_time <= NOW()) "
            + "     OR (next_query_time IS NULL AND update_time < DATE_SUB(NOW(), INTERVAL #{timeoutSeconds} SECOND))) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectVendorAcceptedForReconcile(@Param("timeoutSeconds") long timeoutSeconds,
                                                     @Param("limit") int limit);

    /**
     * 查询到达主动查单时间的 45 结果未知记录（排除明确为 EMAIL 的记录）。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, vendor_code, vendor_msg_id, status, query_count, next_query_time, "
            + "expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 45 "
            + "AND (channel_type IS NULL OR channel_type <> 'EMAIL') "
            + "AND (vendor_code IS NULL OR vendor_code <> 'EMAIL_MOCK') "
            + "AND ((next_query_time IS NOT NULL AND next_query_time <= NOW()) "
            + "     OR (next_query_time IS NULL AND update_time < DATE_SUB(NOW(), INTERVAL #{initialDelaySeconds} SECOND))) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectUnknownForReconcile(@Param("initialDelaySeconds") long initialDelaySeconds,
                                              @Param("limit") int limit);

    /**
     * 纯 Push 模式（主动查单关闭）下，查询超过回执兜底窗口的 45 结果未知记录。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, vendor_code, vendor_msg_id, status, query_count, next_query_time, "
            + "expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 45 "
            + "AND (channel_type IS NULL OR channel_type <> 'EMAIL') "
            + "AND (vendor_code IS NULL OR vendor_code <> 'EMAIL_MOCK') "
            + "AND update_time < DATE_SUB(NOW(), INTERVAL #{fallbackTimeoutSeconds} SECOND) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectUnknownForPushFallback(@Param("fallbackTimeoutSeconds") long fallbackTimeoutSeconds,
                                                 @Param("limit") int limit);

    /**
     * 统一记录一次未收敛的 20/45 主动反查，按阶梯退避设置下次反查时间（CAS 校验 query_count）。
     */
    @Update("UPDATE msg_record "
            + "SET query_count = query_count + 1, "
            + "    next_query_time = DATE_ADD(NOW(), INTERVAL #{delaySeconds} SECOND) "
            + "WHERE id = #{id} AND status = #{expectedStatus} AND query_count = #{expectedQueryCount}")
    int scheduleNextQuery(@Param("id") Long id,
                          @Param("expectedStatus") int expectedStatus,
                          @Param("expectedQueryCount") int expectedQueryCount,
                          @Param("delaySeconds") long delaySeconds);

    /**
     * 45 主动反查确认供应商已受理（PENDING）：补填外部流水号、转入 20 并同步递增 query_count。
     */
    @Update("UPDATE msg_record "
            + "SET status = 20, "
            + "    vendor_code = COALESCE(NULLIF(vendor_code, ''), #{vendorCode}), "
            + "    vendor_msg_id = COALESCE(NULLIF(vendor_msg_id, ''), #{vendorMsgId}), "
            + "    fail_reason = NULL, "
            + "    error_code = NULL, "
            + "    query_count = query_count + 1, "
            + "    next_query_time = DATE_ADD(NOW(), INTERVAL #{delaySeconds} SECOND), "
            + "    next_retry_time = NULL "
            + "WHERE id = #{id} AND status = 45 AND query_count = #{expectedQueryCount}")
    int promoteUnknownToVendorAccepted(@Param("id") Long id,
                                       @Param("expectedQueryCount") int expectedQueryCount,
                                       @Param("vendorCode") String vendorCode,
                                       @Param("vendorMsgId") String vendorMsgId,
                                       @Param("delaySeconds") long delaySeconds);

    /**
     * 20/45 主动反查达到最大次数仍未拿到终态：统一保守终止追踪并落 40 (5003)。
     */
    @Update("UPDATE msg_record "
            + "SET status = 40, "
            + "    vendor_code = COALESCE(NULLIF(vendor_code, ''), #{vendorCode}), "
            + "    vendor_msg_id = COALESCE(NULLIF(vendor_msg_id, ''), #{vendorMsgId}), "
            + "    query_count = query_count + 1, "
            + "    error_code = #{errorCode}, "
            + "    fail_reason = #{failReason}, "
            + "    next_query_time = NULL, "
            + "    next_retry_time = NULL "
            + "WHERE id = #{id} AND status = #{expectedStatus} AND query_count = #{expectedQueryCount}")
    int terminateQueryExhausted(@Param("id") Long id,
                                @Param("expectedStatus") int expectedStatus,
                                @Param("expectedQueryCount") int expectedQueryCount,
                                @Param("vendorCode") String vendorCode,
                                @Param("vendorMsgId") String vendorMsgId,
                                @Param("errorCode") int errorCode,
                                @Param("failReason") String failReason);

    /**
     * 查询已到阶梯重投时间的 40 可重试失败记录（仅限 5000/5001/5002，自动排除过期、群发撤回、5003 超时与运营商拒收）。
     */
    @Select("SELECT id, message_id, biz_id, template_code, channel_type, priority, receiver, "
            + "rendered_content, vendor_code, error_code, expire_time, requeue_count, create_time "
            + "FROM msg_record "
            + "WHERE status = 40 "
            + "AND next_retry_time IS NOT NULL "
            + "AND next_retry_time <= NOW() "
            + "AND error_code IN (5000, 5001, 5002) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<MsgRecord> selectFailedDueForAutoRetry(@Param("limit") int limit);

    /**
     * 统一 CAS 重置回 10 已受理准备自动补投（覆盖 10 滞留、15 邮件、20/45 查无记录与 40 到点重投）：
     * 递增 {@code requeue_count}、刷新 {@code update_time}，并清空历史通道流水、错误与查单/重投调度字段。
     */
    @Update("UPDATE msg_record "
            + "SET status = 10, "
            + "    requeue_count = requeue_count + 1, "
            + "    vendor_code = NULL, "
            + "    vendor_msg_id = NULL, "
            + "    fail_reason = NULL, "
            + "    error_code = NULL, "
            + "    query_count = 0, "
            + "    next_query_time = NULL, "
            + "    next_retry_time = NULL, "
            + "    update_time = NOW() "
            + "WHERE id = #{id} "
            + "AND status = #{expectedStatus} "
            + "AND requeue_count = #{expectedRequeueCount} "
            + "AND (expire_time IS NULL OR expire_time > NOW())")
    int claimForRequeue(@Param("id") Long id,
                        @Param("expectedStatus") int expectedStatus,
                        @Param("expectedRequeueCount") int expectedRequeueCount);

    /**
     * 管理端监控概览：按 create_time 时间窗聚合核心指标（走 idx_create_time 索引范围扫描）。
     */
    @Select("""
            SELECT
                COUNT(*) AS totalCount,
                COALESCE(SUM(CASE WHEN channel_type = 'EMAIL' OR vendor_code = 'EMAIL_MOCK' THEN 0 ELSE 1 END), 0) AS smsCount,
                COALESCE(SUM(CASE WHEN channel_type = 'EMAIL' OR vendor_code = 'EMAIL_MOCK' THEN 1 ELSE 0 END), 0) AS emailCount,
                COALESCE(SUM(CASE WHEN status = 30 THEN 1 ELSE 0 END), 0) AS deliveredCount,
                COALESCE(SUM(CASE WHEN status = 40 THEN 1 ELSE 0 END), 0) AS failedCount,
                COALESCE(SUM(CASE WHEN status = 40 AND fail_reason = '群发任务已撤回' THEN 1 ELSE 0 END), 0) AS cancelledFailedCount,
                COALESCE(SUM(CASE WHEN status = 45 THEN 1 ELSE 0 END), 0) AS unknownCount,
                COALESCE(SUM(CASE WHEN status = 10 THEN 1 ELSE 0 END), 0) AS acceptedCount,
                COALESCE(SUM(CASE WHEN status = 15 THEN 1 ELSE 0 END), 0) AS sendingCount,
                COALESCE(SUM(CASE WHEN status = 20 THEN 1 ELSE 0 END), 0) AS vendorAcceptedCount,
                COALESCE(SUM(CASE WHEN vendor_code = 'VENDOR_A' THEN 1 ELSE 0 END), 0) AS vendorACount,
                COALESCE(SUM(CASE WHEN vendor_code = 'VENDOR_B' THEN 1 ELSE 0 END), 0) AS vendorBCount,
                COALESCE(SUM(CASE WHEN vendor_code = 'EMAIL_MOCK' THEN 1 ELSE 0 END), 0) AS emailMockCount
            FROM msg_record
            WHERE create_time >= #{windowStart}
            """)
    MsgRecordSummaryRow selectSummaryStats(@Param("windowStart") LocalDateTime windowStart);

    /**
     * 管理端监控概览：按时间桶聚合发送与送达趋势（1h 按 5 分钟、24h 按小时、7d 按天）。
     */
    @Select("""
            <script>
            SELECT
                <choose>
                    <when test="range == '1h'">
                        CONCAT(DATE_FORMAT(create_time, '%H:'), LPAD(FLOOR(MINUTE(create_time) / 5) * 5, 2, '0'))
                    </when>
                    <when test="range == '7d'">
                        DATE_FORMAT(create_time, '%Y-%m-%d')
                    </when>
                    <otherwise>
                        DATE_FORMAT(create_time, '%m-%d %H:00')
                    </otherwise>
                </choose> AS bucket,
                COUNT(*) AS total,
                COALESCE(SUM(CASE WHEN status = 30 THEN 1 ELSE 0 END), 0) AS delivered,
                COALESCE(SUM(CASE WHEN status = 40 THEN 1 ELSE 0 END), 0) AS failed,
                COALESCE(SUM(CASE WHEN status = 45 THEN 1 ELSE 0 END), 0) AS unknown,
                COALESCE(SUM(CASE WHEN status IN (10, 15, 20) THEN 1 ELSE 0 END), 0) AS inFlight
            FROM msg_record
            WHERE create_time >= #{windowStart}
            GROUP BY bucket
            ORDER BY bucket ASC
            </script>
            """)
    List<DashboardTrendPoint> selectTrendBuckets(@Param("windowStart") LocalDateTime windowStart,
                                                 @Param("range") String range);

    /**
     * 群发任务阶段二收敛统计：利用 uk_biz_id 前缀范围扫描聚合下游投递状态。
     */
    @Select("""
            SELECT
                COUNT(*) AS totalTracked,
                COALESCE(SUM(CASE WHEN status = 30 THEN 1 ELSE 0 END), 0) AS deliveredCount,
                COALESCE(SUM(CASE WHEN status = 40 AND fail_reason = '群发任务已撤回' THEN 1 ELSE 0 END), 0) AS cancelledFailedCount,
                COALESCE(SUM(CASE WHEN status = 40 AND (fail_reason IS NULL OR fail_reason <> '群发任务已撤回') THEN 1 ELSE 0 END), 0) AS otherFailedCount,
                COALESCE(SUM(CASE WHEN status IN (10, 15, 20, 45) THEN 1 ELSE 0 END), 0) AS inFlightCount,
                COALESCE(SUM(CASE WHEN status = 45 THEN 1 ELSE 0 END), 0) AS unknownCount
            FROM msg_record
            WHERE biz_id LIKE CONCAT(#{escapedPrefix}, '%') ESCAPE '!'
            """)
    TaskConvergenceRow selectTaskConvergenceStats(@Param("escapedPrefix") String escapedPrefix);
}
