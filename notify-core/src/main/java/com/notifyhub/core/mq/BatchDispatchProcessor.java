package com.notifyhub.core.mq;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.batch.TaskCancelChecker;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.LogBusProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 群发分片批消息处理器：拆包上报初始流水并复用单条外发链路，每次外发前二次校验任务撤回标记。
 */
@Slf4j
@Component
public class BatchDispatchProcessor {

    public static final String TASK_CANCELLED_REASON = "群发任务已撤回";

    private final TaskCancelChecker taskCancelChecker;
    private final MsgRecordMapper msgRecordMapper;
    private final ConsumerSendBridge sendBridge;
    private final LogBusProperties logBusProperties;
    private final RedisDispatchClaimGuard dispatchClaimGuard;
    private final MsgLogEventPublisher msgLogEventPublisher;

    public BatchDispatchProcessor(TaskCancelChecker taskCancelChecker,
                                  MsgRecordMapper msgRecordMapper,
                                  ConsumerSendBridge sendBridge) {
        this(taskCancelChecker, msgRecordMapper, sendBridge, new LogBusProperties(), null, null);
    }

    @Autowired
    public BatchDispatchProcessor(TaskCancelChecker taskCancelChecker,
                                  MsgRecordMapper msgRecordMapper,
                                  ConsumerSendBridge sendBridge,
                                  LogBusProperties logBusProperties,
                                  RedisDispatchClaimGuard dispatchClaimGuard,
                                  MsgLogEventPublisher msgLogEventPublisher) {
        this.taskCancelChecker = taskCancelChecker;
        this.msgRecordMapper = msgRecordMapper;
        this.sendBridge = sendBridge;
        this.logBusProperties = logBusProperties;
        this.dispatchClaimGuard = dispatchClaimGuard;
        this.msgLogEventPublisher = msgLogEventPublisher;
    }

    /**
     * 处理单个群发分片批消息。
     *
     * <ul>
     *   <li>整批处理前及每条外发前均校验 {@code taskId} 撤回标记；命中时批量上报/落库 {@code 40} 拦截流水并直接 ACK</li>
     *   <li>V5 日志总线模式向 {@link MqTopics#MSG_LOG} 投递 {@code 10/40} 事件，外发去重由 Redis 抢占锁保障；
     *       V4 模式通过 {@code INSERT IGNORE} 与数据库行锁抢占保障</li>
     *   <li>若中途某条发生可重试异常且未耗尽重试，异常上抛触发整批重投；已外发条目自动跳过，不重复发送</li>
     * </ul>
     */
    public void process(BatchDispatchMessage batch, int reconsumeTimes, int lastReconsumeTime) {
        if (batch == null || batch.getItems() == null || batch.getItems().isEmpty()) {
            log.warn("收到空的群发批消息，直接跳过");
            return;
        }

        String taskId = batch.getTaskId();
        List<BatchDispatchItem> items = batch.getItems();
        if (taskCancelChecker.isCancelled(taskId)) {
            recordCancelledItems(batch, items, reconsumeTimes);
            log.info("群发批消息命中撤回标记，整批拦截并ACK: taskId={}, batchNo={}, cancelledCount={}",
                    taskId, batch.getBatchNo(), items.size());
            return;
        }

        int processed = 0;
        for (int i = 0; i < items.size(); i++) {
            if (taskCancelChecker.isCancelled(taskId)) {
                List<BatchDispatchItem> remaining = items.subList(i, items.size());
                recordCancelledItems(batch, remaining, reconsumeTimes);
                log.info("群发批消息消费中途命中撤回标记，中止剩余发送并ACK: taskId={}, batchNo={}, "
                                + "processed={}, cancelledCount={}",
                        taskId, batch.getBatchNo(), processed, remaining.size());
                return;
            }

            BatchDispatchItem item = items.get(i);
            ensureAcceptedRecord(batch, item, reconsumeTimes);

            MessageDispatchTask singleTask = MessageDispatchTask.builder()
                    .messageId(item.getMessageId())
                    .bizId(item.getBizId())
                    .templateCode(batch.getTemplateCode())
                    .channelType(batch.getChannelType())
                    .priority(batch.getPriority())
                    .receiver(item.getReceiver())
                    .renderedContent(item.getRenderedContent())
                    .expireAtMillis(batch.getExpireAtMillis())
                    .build();
            sendBridge.dispatch(singleTask, reconsumeTimes, lastReconsumeTime, "低优群发短信");
            processed++;
        }

        log.info("群发批消息消费完成: taskId={}, batchNo={}, count={}",
                taskId, batch.getBatchNo(), processed);
    }

    private void ensureAcceptedRecord(BatchDispatchMessage batch, BatchDispatchItem item, int reconsumeTimes) {
        if (isLogBusEnabled()) {
            // 重投批次中已持有外发抢占锁的条目已完成处理，无需重复发送 10 事件
            if (reconsumeTimes > 0 && dispatchClaimGuard != null
                    && dispatchClaimGuard.isClaimed(item.getMessageId())) {
                return;
            }
            msgLogEventPublisher.publish(MsgLogEvent.accepted(batch, item));
            return;
        }
        msgRecordMapper.insertIgnore(MsgRecord.builder()
                .messageId(item.getMessageId())
                .bizId(item.getBizId())
                .templateCode(batch.getTemplateCode())
                .channelType(batch.getChannelType())
                .priority(batch.getPriority())
                .receiver(item.getReceiver())
                .renderedContent(item.getRenderedContent())
                .status(MsgStatus.ACCEPTED)
                .expireTime(MessageDispatchTask.toLocalDateTime(batch.getExpireAtMillis()))
                .build());
    }

    private void recordCancelledItems(BatchDispatchMessage batch, List<BatchDispatchItem> items, int reconsumeTimes) {
        if (items.isEmpty()) {
            return;
        }
        if (isLogBusEnabled()) {
            List<MsgLogEvent> events = new ArrayList<>(items.size());
            for (BatchDispatchItem item : items) {
                if (reconsumeTimes > 0 && dispatchClaimGuard != null
                        && dispatchClaimGuard.isClaimed(item.getMessageId())) {
                    continue;
                }
                events.add(MsgLogEvent.batchCancelled(batch, item, TASK_CANCELLED_REASON));
            }
            msgLogEventPublisher.publishBatch(events);
            return;
        }

        List<MsgRecord> records = new ArrayList<>(items.size());
        List<String> messageIds = reconsumeTimes > 0 ? new ArrayList<>(items.size()) : null;
        for (BatchDispatchItem item : items) {
            records.add(MsgRecord.builder()
                    .messageId(item.getMessageId())
                    .bizId(item.getBizId())
                    .templateCode(batch.getTemplateCode())
                    .channelType(batch.getChannelType())
                    .priority(batch.getPriority())
                    .receiver(item.getReceiver())
                    .renderedContent(item.getRenderedContent())
                    .status(MsgStatus.FAILED)
                    .failReason(TASK_CANCELLED_REASON)
                    .expireTime(MessageDispatchTask.toLocalDateTime(batch.getExpireAtMillis()))
                    .build());
            if (messageIds != null) {
                messageIds.add(item.getMessageId());
            }
        }
        msgRecordMapper.batchInsertIgnore(records);

        // 若本批是重投消息，前一次尝试可能已为部分待重试条目写入过 status=10，此处仅推进仍处于 10 的记录
        if (messageIds != null && !messageIds.isEmpty()) {
            msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .in(MsgRecord::getMessageId, messageIds)
                    .eq(MsgRecord::getStatus, MsgStatus.ACCEPTED)
                    .set(MsgRecord::getStatus, MsgStatus.FAILED)
                    .set(MsgRecord::getFailReason, TASK_CANCELLED_REASON));
        }
    }

    private boolean isLogBusEnabled() {
        return logBusProperties != null && logBusProperties.isEnabled();
    }
}
