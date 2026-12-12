package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.batch.TaskCancelChecker;
import com.notifyhub.core.channel.EmailChannelSender;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.LogBusProperties;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.mq.BatchDispatchProcessor;
import com.notifyhub.core.mq.MessageDispatchExecutor;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.RedisDispatchClaimGuard;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

/**
 * 统一补偿决策与护栏引擎：收口所有「退回 10 重投 vs 终态落 40」的策略判断。
 *
 * <p>固定 5 道护栏顺序（全状态一致）：
 * <ol>
 *   <li>解析路由（快照优先，缺失回查模板）；</li>
 *   <li>高优短信（SMS + priority=1）绝不后台补投，直接按是否过期落 40；</li>
 *   <li>校验群发任务撤回标记；</li>
 *   <li>基于数据库时间基准校验有效期；</li>
 *   <li>校验全局自动补投上限（{@code maxAutoRequeueCount}），未达上限则单条 CAS 重置为干净的 {@code 10} 并普通 {@code syncSend} 补投。</li>
 * </ol>
 */
@Slf4j
@Component
public class CompensationPolicy {

    public static final String HIGH_PRIORITY_STALE_DROP_REASON = "高优消息滞留超时，已直接丢弃不再补发";
    public static final String AUTO_RETRY_EXHAUSTED_REASON = "后台自动重投达到上限仍未成功，已放弃";
    public static final String ROUTE_MISSING_FAIL_REASON = "消息缺少路由快照且无法回查模板，已放弃";
    public static final String VENDOR_RECORD_NOT_FOUND_REASON = "主动反查未命中供应商受理记录，已放弃";

    private static final String BATCH_BIZ_ID_PREFIX = "TASK_";

    private final MsgRecordMapper msgRecordMapper;
    private final StatusReaperProperties properties;
    private final RocketMQTemplate rocketMQTemplate;
    private final TemplateCacheService templateCacheService;
    private final TaskCancelChecker taskCancelChecker;
    private final LogBusProperties logBusProperties;
    private final RedisDispatchClaimGuard dispatchClaimGuard;

    public CompensationPolicy(MsgRecordMapper msgRecordMapper,
                              StatusReaperProperties properties,
                              RocketMQTemplate rocketMQTemplate,
                              TemplateCacheService templateCacheService,
                              TaskCancelChecker taskCancelChecker) {
        this(msgRecordMapper, properties, rocketMQTemplate, templateCacheService, taskCancelChecker,
                new LogBusProperties(), null);
    }

    @Autowired
    public CompensationPolicy(MsgRecordMapper msgRecordMapper,
                              StatusReaperProperties properties,
                              RocketMQTemplate rocketMQTemplate,
                              TemplateCacheService templateCacheService,
                              TaskCancelChecker taskCancelChecker,
                              LogBusProperties logBusProperties,
                              RedisDispatchClaimGuard dispatchClaimGuard) {
        this.msgRecordMapper = msgRecordMapper;
        this.properties = properties;
        this.rocketMQTemplate = rocketMQTemplate;
        this.templateCacheService = templateCacheService;
        this.taskCancelChecker = taskCancelChecker;
        this.logBusProperties = logBusProperties;
        this.dispatchClaimGuard = dispatchClaimGuard;
    }

    /**
     * 获取当前数据库时间基准；仅在纯单测 mock 未 stub 时退化为本地时间。
     */
    public LocalDateTime currentDbNow() {
        LocalDateTime dbNow = msgRecordMapper.selectDbNow();
        return dbNow != null ? dbNow : LocalDateTime.now();
    }

    /**
     * 按统一护栏决定将记录退回 {@code 10} 补投 MQ，还是收口为终态 {@code 40}。
     *
     * @param record               待处置流水记录
     * @param fromStatus           期望当前状态（用于 CAS 防并发覆写）
     * @param nonEligibleErrorCode 不可补投（高优直弃等）时写入的业务错误码
     * @param nonEligibleReason    不可补投时写入的失败原因
     * @param dbNow                本轮扫表读取的数据库当前时间
     * @return {@code true} 表示本次确实推进了数据库状态
     */
    public boolean requeueOrTerminate(MsgRecord record,
                                      int fromStatus,
                                      int nonEligibleErrorCode,
                                      String nonEligibleReason,
                                      LocalDateTime dbNow) {
        RouteInfo route = resolveRoute(record);
        if (route == null) {
            if (fromStatus == MsgStatus.FAILED) {
                clearNextRetryTime(record);
                return false;
            }
            return dropToFailed(record, fromStatus, ErrorCode.SYSTEM_ERROR.getCode(), ROUTE_MISSING_FAIL_REASON);
        }

        if (StatusReaperProperties.isHighPrioritySms(route.channelType(), route.priority())
                || !StatusReaperProperties.isAutoRetryEligible(route.channelType(), route.priority())) {
            if (fromStatus == MsgStatus.FAILED) {
                clearNextRetryTime(record);
                return false;
            }
            if (isExpired(record, dbNow)) {
                return dropToFailed(record, fromStatus,
                        ErrorCode.MESSAGE_EXPIRED.getCode(), MessageDispatchExecutor.EXPIRED_FAIL_REASON);
            }
            return dropToFailed(record, fromStatus, nonEligibleErrorCode, nonEligibleReason);
        }

        if (isBatchCancelled(record)) {
            return markCancelled(record, fromStatus);
        }

        if (isExpired(record, dbNow)) {
            return dropToFailed(record, fromStatus,
                    ErrorCode.MESSAGE_EXPIRED.getCode(), MessageDispatchExecutor.EXPIRED_FAIL_REASON);
        }

        int currentCount = safeCount(record.getRequeueCount());
        if (currentCount >= properties.getMaxAutoRequeueCount()) {
            int exhaustedErrorCode = (fromStatus == MsgStatus.FAILED && record.getErrorCode() != null)
                    ? record.getErrorCode()
                    : ErrorCode.SYSTEM_ERROR.getCode();
            return dropToFailed(record, fromStatus, exhaustedErrorCode, AUTO_RETRY_EXHAUSTED_REASON);
        }

        int claimed = msgRecordMapper.claimForRequeue(record.getId(), fromStatus, currentCount);
        if (claimed == 0) {
            return false;
        }
        // V5 日志总线模式下补投前释放旧 Redis 消费抢占锁，否则补投消息会被消费端误判重复丢弃
        if (logBusProperties != null && logBusProperties.isEnabled() && dispatchClaimGuard != null) {
            dispatchClaimGuard.release(record.getMessageId());
        }
        int nextAttempt = currentCount + 1;
        dispatchPlainCompensation(MqTopics.resolveTopic(route.channelType(), route.priority()),
                buildDispatchTask(record, route), fromStatus, nextAttempt);
        return true;
    }

    /**
     * 条件更新为终态失败 {@code 40}，同步清空后续查单与自动重投调度时间。
     */
    public boolean dropToFailed(MsgRecord record, int expectedStatus, Integer errorCode, String failReason) {
        var update = Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, record.getId())
                .eq(MsgRecord::getStatus, expectedStatus)
                .set(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getFailReason, failReason)
                .set(MsgRecord::getNextQueryTime, null)
                .set(MsgRecord::getNextRetryTime, null);
        if (errorCode != null) {
            update.set(MsgRecord::getErrorCode, errorCode);
        }
        int affected = msgRecordMapper.update(null, update);
        if (affected > 0) {
            log.error("[ALERT] 消息已转终态失败不再补发: messageId={}, fromStatus={}, errorCode={}, reason={}",
                    record.getMessageId(), expectedStatus, errorCode, failReason);
            return true;
        }
        return false;
    }

    /**
     * 命中群发任务撤回标记时中止补投并落 {@code 40}（清空 {@code error_code}，绝不再次进入 40 自动重试）。
     */
    public boolean markCancelled(MsgRecord record, int expectedStatus) {
        int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, record.getId())
                .eq(MsgRecord::getStatus, expectedStatus)
                .set(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getErrorCode, null)
                .set(MsgRecord::getFailReason, BatchDispatchProcessor.TASK_CANCELLED_REASON)
                .set(MsgRecord::getNextQueryTime, null)
                .set(MsgRecord::getNextRetryTime, null));
        if (affected > 0) {
            log.info("命中群发任务撤回标记，中止自动补投并落 40: messageId={}, fromStatus={}, bizId={}",
                    record.getMessageId(), expectedStatus, record.getBizId());
            return true;
        }
        return false;
    }

    /**
     * 唯一路由解析入口：优先使用流水快照，其次按 {@code EMAIL_MOCK} 识别，最后回查模板缓存。
     */
    public RouteInfo resolveRoute(MsgRecord record) {
        if (StringUtils.hasText(record.getChannelType()) && record.getPriority() != null) {
            return new RouteInfo(record.getChannelType(), record.getPriority());
        }
        if (EmailChannelSender.EMAIL_VENDOR_CODE.equals(record.getVendorCode())) {
            return new RouteInfo(EmailChannelSender.CHANNEL_EMAIL, 2);
        }
        if (!StringUtils.hasText(record.getTemplateCode())) {
            return null;
        }
        try {
            MsgTemplate template = templateCacheService.getByTemplateCode(record.getTemplateCode());
            if (template == null || !StringUtils.hasText(template.getChannelType()) || template.getPriority() == null) {
                return null;
            }
            return new RouteInfo(template.getChannelType(), template.getPriority());
        } catch (RuntimeException ex) {
            log.warn("扫尾反查模板补全路由快照失败: messageId={}, templateCode={}, error={}",
                    record.getMessageId(), record.getTemplateCode(), ex.getMessage());
            return null;
        }
    }

    /**
     * 基于数据库时间基准判定消息是否已过有效发送截止时间（与 SQL {@code expire_time <= NOW()} 严格对齐）。
     */
    public boolean isExpired(MsgRecord record, LocalDateTime dbNow) {
        LocalDateTime expireTime = record.getExpireTime();
        LocalDateTime effectiveNow = dbNow != null ? dbNow : LocalDateTime.now();
        return expireTime != null && !expireTime.isAfter(effectiveNow);
    }

    public boolean isBatchCancelled(MsgRecord record) {
        if (taskCancelChecker == null || !StringUtils.hasText(record.getBizId())) {
            return false;
        }
        String bizId = record.getBizId();
        if (!bizId.startsWith(BATCH_BIZ_ID_PREFIX)) {
            return false;
        }
        int lastUnderscore = bizId.lastIndexOf('_');
        if (lastUnderscore <= BATCH_BIZ_ID_PREFIX.length()) {
            return false;
        }
        String taskId = bizId.substring(0, lastUnderscore);
        try {
            return taskCancelChecker.isCancelled(taskId);
        } catch (RuntimeException ex) {
            log.warn("校验群发撤回状态失败，保守继续判断: taskId={}, error={}", taskId, ex.getMessage());
            return false;
        }
    }

    private void clearNextRetryTime(MsgRecord record) {
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getId, record.getId())
                .eq(MsgRecord::getStatus, MsgStatus.FAILED)
                .set(MsgRecord::getNextRetryTime, null));
    }

    private void dispatchPlainCompensation(String topic, MessageDispatchTask task, int fromStatus, int attempt) {
        try {
            // 补偿重投必须使用普通 syncSend：流水记录已存在，不能复用会执行 INSERT 的事务消息发送器
            SendResult result = rocketMQTemplate.syncSend(topic, task);
            if (result != null && result.getSendStatus() == SendStatus.SEND_OK) {
                log.info("扫尾补偿重投 MQ 成功: messageId={}, fromStatus={}, topic={}, attempt={}, msgId={}",
                        task.getMessageId(), fromStatus, topic, attempt, result.getMsgId());
                return;
            }
            String sendStatus = result == null ? "null" : String.valueOf(result.getSendStatus());
            log.error("[ALERT] 扫尾补偿重投 MQ 状态异常: messageId={}, fromStatus={}, topic={}, attempt={}, sendStatus={}",
                    task.getMessageId(), fromStatus, topic, attempt, sendStatus);
        } catch (RuntimeException ex) {
            log.error("[ALERT] 扫尾补偿重投 MQ 失败，将在下一轮扫尾窗口重试: messageId={}, fromStatus={}, topic={}, attempt={}, error={}",
                    task.getMessageId(), fromStatus, topic, attempt, ex.getMessage(), ex);
        }
    }

    private MessageDispatchTask buildDispatchTask(MsgRecord record, RouteInfo route) {
        return MessageDispatchTask.builder()
                .messageId(record.getMessageId())
                .bizId(record.getBizId())
                .templateCode(record.getTemplateCode())
                .channelType(route.channelType())
                .priority(route.priority())
                .receiver(record.getReceiver())
                .renderedContent(record.getRenderedContent())
                .createdAtMillis(MessageDispatchTask.toEpochMillis(record.getCreateTime()))
                .expireAtMillis(MessageDispatchTask.toEpochMillis(record.getExpireTime()))
                .build();
    }

    private int safeCount(Integer value) {
        return value == null ? 0 : value;
    }

    public record RouteInfo(String channelType, Integer priority) {
    }
}
