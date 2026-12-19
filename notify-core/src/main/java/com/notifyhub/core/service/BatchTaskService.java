package com.notifyhub.core.service;

import com.notifyhub.core.batch.BatchLineParser;
import com.notifyhub.core.batch.BatchTaskStateStore;
import com.notifyhub.core.batch.BatchTaskStats;
import com.notifyhub.core.batch.BatchTaskStatus;
import com.notifyhub.core.batch.TaskCancelChecker;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.common.ReceiverFormatValidator;
import com.notifyhub.core.config.BatchTaskExecutorConfig;
import com.notifyhub.core.config.BatchTaskProperties;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgBatchTaskMapper;
import com.notifyhub.core.model.dto.BatchTaskCancelResp;
import com.notifyhub.core.model.dto.BatchTaskSubmitResp;
import com.notifyhub.core.model.entity.MsgBatchTask;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.mq.BatchDispatchItem;
import com.notifyhub.core.mq.BatchDispatchMessage;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.TaskCancelEvent;
import com.notifyhub.core.risk.BlacklistChecker;
import com.notifyhub.core.risk.SensitiveWordFilter;
import com.notifyhub.core.risk.SmsBillingCalculator;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

/**
 * 大流量人群包流式分片群发服务。
 *
 * <p>核心防 OOM 保障：</p>
 * <ol>
 *   <li>入口同步阶段通过流式 {@link InputStream#transferTo(OutputStream)} 将上传文件转存至临时文件，
 *       避免 HTTP 返回后容器清理临时上传文件导致异步线程读流失败，且不在内存中缓存全量文件字节。</li>
 *   <li>后台线程严格使用 {@link BufferedReader#readLine()} 逐行读取，配合定长候补缓冲与 500 条分片缓冲，
 *       无论文件为十万行还是百万行，JVM 堆内存占用恒定在 MB 级别。</li>
 *   <li>流式读取与分片入队循环内持续检查 Redis 撤回标记，一旦任务取消立即中止读取与后续投递。</li>
 * </ol>
 */
@Slf4j
@Service
public class BatchTaskService {

    private static final int TEMPLATE_ENABLED_STATUS = 1;
    private static final String CHANNEL_SMS = "SMS";
    private static final int LOW_PRIORITY = 2;
    private static final String TASK_ID_PREFIX = "TASK_";
    private static final String MESSAGE_ID_PREFIX = "MSG_";

    private final TemplateCacheService templateCacheService;
    private final SensitiveWordFilter sensitiveWordFilter;
    private final SmsBillingCalculator smsBillingCalculator;
    private final BlacklistChecker blacklistChecker;
    private final TaskCancelChecker taskCancelChecker;
    private final BatchTaskStateStore batchTaskStateStore;
    private final RocketMQTemplate rocketMQTemplate;
    private final BatchTaskProperties properties;
    private final StatusReaperProperties statusProperties;
    private final ThreadPoolTaskExecutor batchTaskExecutor;
    private final MsgBatchTaskMapper msgBatchTaskMapper;

    public BatchTaskService(
            TemplateCacheService templateCacheService,
            SensitiveWordFilter sensitiveWordFilter,
            SmsBillingCalculator smsBillingCalculator,
            BlacklistChecker blacklistChecker,
            TaskCancelChecker taskCancelChecker,
            BatchTaskStateStore batchTaskStateStore,
            RocketMQTemplate rocketMQTemplate,
            BatchTaskProperties properties,
            @Qualifier(BatchTaskExecutorConfig.BATCH_TASK_EXECUTOR) ThreadPoolTaskExecutor batchTaskExecutor) {
        this(templateCacheService, sensitiveWordFilter, smsBillingCalculator, blacklistChecker,
                taskCancelChecker, batchTaskStateStore, rocketMQTemplate, properties,
                new StatusReaperProperties(), batchTaskExecutor, null);
    }

    public BatchTaskService(
            TemplateCacheService templateCacheService,
            SensitiveWordFilter sensitiveWordFilter,
            SmsBillingCalculator smsBillingCalculator,
            BlacklistChecker blacklistChecker,
            TaskCancelChecker taskCancelChecker,
            BatchTaskStateStore batchTaskStateStore,
            RocketMQTemplate rocketMQTemplate,
            BatchTaskProperties properties,
            StatusReaperProperties statusProperties,
            @Qualifier(BatchTaskExecutorConfig.BATCH_TASK_EXECUTOR) ThreadPoolTaskExecutor batchTaskExecutor) {
        this(templateCacheService, sensitiveWordFilter, smsBillingCalculator, blacklistChecker,
                taskCancelChecker, batchTaskStateStore, rocketMQTemplate, properties,
                statusProperties, batchTaskExecutor, null);
    }

    @Autowired
    public BatchTaskService(
            TemplateCacheService templateCacheService,
            SensitiveWordFilter sensitiveWordFilter,
            SmsBillingCalculator smsBillingCalculator,
            BlacklistChecker blacklistChecker,
            TaskCancelChecker taskCancelChecker,
            BatchTaskStateStore batchTaskStateStore,
            RocketMQTemplate rocketMQTemplate,
            BatchTaskProperties properties,
            StatusReaperProperties statusProperties,
            @Qualifier(BatchTaskExecutorConfig.BATCH_TASK_EXECUTOR) ThreadPoolTaskExecutor batchTaskExecutor,
            MsgBatchTaskMapper msgBatchTaskMapper) {
        this.templateCacheService = templateCacheService;
        this.sensitiveWordFilter = sensitiveWordFilter;
        this.smsBillingCalculator = smsBillingCalculator;
        this.blacklistChecker = blacklistChecker;
        this.taskCancelChecker = taskCancelChecker;
        this.batchTaskStateStore = batchTaskStateStore;
        this.rocketMQTemplate = rocketMQTemplate;
        this.properties = properties;
        this.statusProperties = statusProperties;
        this.batchTaskExecutor = batchTaskExecutor;
        this.msgBatchTaskMapper = msgBatchTaskMapper;
    }

    /**
     * 接收人群包上传，初始化 Redis 任务状态为 {@code RUNNING} 后立即返回 {@code taskId}，
     * 并提交后台线程流式分片投递至低优短信主题。
     */
    public BatchTaskSubmitResp submitBatchSend(MultipartFile file, String templateCode) {
        String normalizedTemplateCode = StringUtils.hasText(templateCode) ? templateCode.trim() : null;
        if (normalizedTemplateCode == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "templateCode不能为空");
        }
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "人群包文件不能为空");
        }

        MsgTemplate template = templateCacheService.getByTemplateCode(normalizedTemplateCode);
        if (template == null) {
            throw new BizException(ErrorCode.TEMPLATE_NOT_FOUND);
        }
        if (!Integer.valueOf(TEMPLATE_ENABLED_STATUS).equals(template.getStatus())) {
            throw new BizException(ErrorCode.TEMPLATE_DISABLED);
        }
        if (!CHANNEL_SMS.equals(template.getChannelType())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "人群包群发当前仅支持 SMS 模板");
        }

        String taskId = generateTaskId();
        Path stagedFile = stageUploadToTempFile(taskId, file);

        try {
            batchTaskStateStore.initRunning(taskId, normalizedTemplateCode);
        } catch (RuntimeException ex) {
            deleteQuietly(stagedFile);
            log.error("初始化群发任务 Redis 状态失败: taskId={}", taskId, ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR, "初始化群发任务状态失败");
        }

        safeInsertTaskMetadata(taskId, normalizedTemplateCode, file.getOriginalFilename());

        try {
            batchTaskExecutor.execute(() -> processStagedFile(taskId, template, stagedFile));
        } catch (RejectedExecutionException ex) {
            deleteQuietly(stagedFile);
            safeMarkFailed(taskId, new BatchTaskStats(), "后台群发任务队列已满");
            throw new BizException(ErrorCode.SYSTEM_ERROR, "当前群发任务繁忙，请稍后重试");
        }

        log.info("群发任务已受理: taskId={}, templateCode={}, fileName={}, fileSize={}",
                taskId, normalizedTemplateCode, file.getOriginalFilename(), file.getSize());
        return BatchTaskSubmitResp.builder()
                .taskId(taskId)
                .templateCode(normalizedTemplateCode)
                .status(BatchTaskStatus.RUNNING.name())
                .build();
    }

    /**
     * 秒级撤回群发任务：写入 Redis 撤回标记（{@code SET notify:task:cancel:{taskId} 1 EX 86400}）、
     * 立即刷新本节点 Caffeine 撤回集合、同步更新任务状态并向 {@link MqTopics#TASK_CANCEL} 发送广播。
     *
     * <p>支持幂等重复调用：重复撤回会刷新撤回标记 TTL 并重新广播，确保网络抖动场景下可二次补发止损。</p>
     */
    public BatchTaskCancelResp cancelTask(String taskId) {
        String normalizedTaskId = StringUtils.hasText(taskId) ? taskId.trim() : null;
        if (normalizedTaskId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "taskId不能为空");
        }

        boolean taskExists = batchTaskStateStore.exists(normalizedTaskId)
                || taskCancelChecker.hasCancelFlag(normalizedTaskId)
                || existsInDb(normalizedTaskId);
        if (!taskExists) {
            throw new BizException(ErrorCode.TASK_NOT_FOUND);
        }

        boolean firstCancel;
        try {
            firstCancel = taskCancelChecker.markCancelled(normalizedTaskId);
        } catch (RuntimeException ex) {
            log.error("写入群发任务撤回标记失败: taskId={}", normalizedTaskId, ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR, "写入群发任务撤回标记失败");
        }

        safeMarkCancelledStatus(normalizedTaskId);

        LocalDateTime cancelledTime = LocalDateTime.now();
        safePersistCancelled(normalizedTaskId, cancelledTime);
        String cancelledAt = cancelledTime.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        TaskCancelEvent event = TaskCancelEvent.builder()
                .taskId(normalizedTaskId)
                .cancelledAt(cancelledAt)
                .build();
        boolean broadcastSent = sendCancelBroadcast(event);

        log.info("群发任务撤回指令已生效: taskId={}, alreadyCancelled={}, broadcastSent={}",
                normalizedTaskId, !firstCancel, broadcastSent);
        return BatchTaskCancelResp.builder()
                .taskId(normalizedTaskId)
                .status(BatchTaskStatus.CANCELLED.name())
                .cancelledAt(cancelledAt)
                .alreadyCancelled(!firstCancel)
                .broadcastSent(broadcastSent)
                .build();
    }

    /**
     * 后台流式逐行读取临时文件、过滤非法行与黑名单、按 chunkSize 封装批消息投递 MQ。
     *
     * <p>包级可见便于单测同步验证完整分片、过滤与撤回逻辑。</p>
     */
    void processStagedFile(String taskId, MsgTemplate template, Path stagedFile) {
        BatchTaskStats stats = new BatchTaskStats();
        int chunkSize = Math.max(1, properties.getChunkSize());
        int cancelCheckInterval = Math.max(1, properties.getCancelCheckIntervalLines());

        List<BatchDispatchItem> candidateBuffer = new ArrayList<>(chunkSize);
        List<BatchDispatchItem> readyBatch = new ArrayList<>(chunkSize);
        BatchLineParser parser = new BatchLineParser();
        boolean cancelled = false;
        int batchNo = 0;

        try (BufferedReader reader = Files.newBufferedReader(stagedFile, StandardCharsets.UTF_8)) {
            if (taskCancelChecker.isCancelled(taskId)) {
                cancelled = true;
            }

            long rawLineNo = 0;
            String line;
            while (!cancelled && (line = reader.readLine()) != null) {
                rawLineNo++;
                if (rawLineNo % cancelCheckInterval == 0 && taskCancelChecker.isCancelled(taskId)) {
                    cancelled = true;
                    break;
                }

                BatchLineParser.ParseOutcome outcome = parser.parseLine(line);
                switch (outcome.type()) {
                    case SKIP, HEADER -> {
                        continue;
                    }
                    case INVALID_HEADER -> throw new IllegalArgumentException(outcome.reason());
                    case INVALID_ROW -> {
                        stats.incrementTotalLines();
                        stats.incrementInvalid();
                        continue;
                    }
                    case DATA -> {
                        stats.incrementTotalLines();
                        BatchDispatchItem item = validateAndBuildItem(
                                taskId, stats.getTotalLines(), template, outcome);
                        if (item == null) {
                            stats.incrementInvalid();
                            continue;
                        }
                        candidateBuffer.add(item);
                    }
                }

                if (candidateBuffer.size() >= chunkSize) {
                    if (taskCancelChecker.isCancelled(taskId)) {
                        cancelled = true;
                        break;
                    }
                    List<BatchDispatchItem> accepted = filterBlacklist(candidateBuffer, stats);
                    candidateBuffer.clear();

                    for (BatchDispatchItem item : accepted) {
                        readyBatch.add(item);
                        if (readyBatch.size() >= chunkSize) {
                            if (taskCancelChecker.isCancelled(taskId)) {
                                cancelled = true;
                                break;
                            }
                            batchNo++;
                            dispatchBatch(taskId, batchNo, template, readyBatch, stats);
                            readyBatch = new ArrayList<>(chunkSize);
                        }
                    }
                }
            }

            if (!cancelled && !candidateBuffer.isEmpty()) {
                if (taskCancelChecker.isCancelled(taskId)) {
                    cancelled = true;
                } else {
                    List<BatchDispatchItem> accepted = filterBlacklist(candidateBuffer, stats);
                    candidateBuffer.clear();
                    for (BatchDispatchItem item : accepted) {
                        readyBatch.add(item);
                        if (readyBatch.size() >= chunkSize) {
                            if (taskCancelChecker.isCancelled(taskId)) {
                                cancelled = true;
                                break;
                            }
                            batchNo++;
                            dispatchBatch(taskId, batchNo, template, readyBatch, stats);
                            readyBatch = new ArrayList<>(chunkSize);
                        }
                    }
                }
            }

            if (!cancelled && !readyBatch.isEmpty()) {
                if (taskCancelChecker.isCancelled(taskId)) {
                    cancelled = true;
                } else {
                    batchNo++;
                    dispatchBatch(taskId, batchNo, template, readyBatch, stats);
                    readyBatch = new ArrayList<>(0);
                }
            }

            if (!cancelled && taskCancelChecker.isCancelled(taskId)) {
                cancelled = true;
            }

            if (cancelled) {
                batchTaskStateStore.markCancelled(taskId, stats);
                safePersistTaskSnapshot(taskId, BatchTaskStatus.CANCELLED.name(), stats, null);
                log.info("群发任务检测到撤回标记，已中止读取与投递: taskId={}, totalLines={}, valid={}, "
                                + "invalid={}, blacklisted={}, dispatchedBatches={}, dispatchedItems={}",
                        taskId, stats.getTotalLines(), stats.getValidCount(), stats.getInvalidCount(),
                        stats.getBlacklistedCount(), stats.getDispatchedBatches(), stats.getDispatchedItems());
            } else {
                batchTaskStateStore.markCompleted(taskId, stats);
                safePersistTaskSnapshot(taskId, BatchTaskStatus.COMPLETED.name(), stats, null);
                log.info("群发任务流式分片投递完成: taskId={}, totalLines={}, valid={}, invalid={}, "
                                + "blacklisted={}, dispatchedBatches={}, dispatchedItems={}",
                        taskId, stats.getTotalLines(), stats.getValidCount(), stats.getInvalidCount(),
                        stats.getBlacklistedCount(), stats.getDispatchedBatches(), stats.getDispatchedItems());
            }
        } catch (Exception ex) {
            log.error("[ALERT] 群发任务流式处理失败: taskId={}, dispatchedBatches={}, error={}",
                    taskId, stats.getDispatchedBatches(), ex.getMessage(), ex);
            safeMarkFailed(taskId, stats, ex.getMessage());
        } finally {
            deleteQuietly(stagedFile);
        }
    }

    private BatchDispatchItem validateAndBuildItem(
            String taskId,
            long dataRowSeq,
            MsgTemplate template,
            BatchLineParser.ParseOutcome outcome) {
        String receiver = outcome.receiver();
        if (!ReceiverFormatValidator.isValid(CHANNEL_SMS, receiver)) {
            return null;
        }

        String rendered;
        try {
            rendered = TemplateRenderer.render(template.getContent(), outcome.params());
        } catch (BizException ex) {
            return null;
        }

        if (TemplateRenderer.containsUnresolvedPlaceholder(rendered)) {
            return null;
        }
        if (sensitiveWordFilter.contains(rendered)) {
            return null;
        }
        int segments = smsBillingCalculator.estimateSegments(rendered);
        if (smsBillingCalculator.exceedsLimit(segments)) {
            return null;
        }

        return BatchDispatchItem.builder()
                .messageId(generateMessageId())
                .bizId(taskId + "_" + dataRowSeq)
                .receiver(receiver)
                .renderedContent(rendered)
                .build();
    }

    private List<BatchDispatchItem> filterBlacklist(List<BatchDispatchItem> candidates, BatchTaskStats stats) {
        List<String> receivers = new ArrayList<>(candidates.size());
        for (BatchDispatchItem candidate : candidates) {
            receivers.add(candidate.getReceiver());
        }
        Set<String> blacklisted = blacklistChecker.filterBlacklisted(CHANNEL_SMS, receivers);
        if (blacklisted.isEmpty()) {
            stats.addValid(candidates.size());
            return new ArrayList<>(candidates);
        }

        List<BatchDispatchItem> accepted = new ArrayList<>(candidates.size());
        long blocked = 0;
        for (BatchDispatchItem candidate : candidates) {
            if (blacklisted.contains(candidate.getReceiver())) {
                blocked++;
            } else {
                accepted.add(candidate);
            }
        }
        stats.addBlacklisted(blocked);
        stats.addValid(accepted.size());
        return accepted;
    }

    private void dispatchBatch(
            String taskId,
            int batchNo,
            MsgTemplate template,
            List<BatchDispatchItem> items,
            BatchTaskStats stats) {
        long ttlSeconds = (template.getTtlSeconds() != null && template.getTtlSeconds() > 0)
                ? template.getTtlSeconds()
                : statusProperties.getLowPriorityDefaultTtlSeconds();
        long expireAtMillis = System.currentTimeMillis() + ttlSeconds * 1000L;

        BatchDispatchMessage batchMessage = BatchDispatchMessage.builder()
                .taskId(taskId)
                .batchNo(batchNo)
                .templateCode(template.getTemplateCode())
                .channelType(CHANNEL_SMS)
                .priority(LOW_PRIORITY)
                .expireAtMillis(expireAtMillis)
                .items(items)
                .build();

        SendResult sendResult = rocketMQTemplate.syncSend(MqTopics.SMS_LOW_BATCH_DESTINATION, batchMessage);
        if (sendResult == null || sendResult.getSendStatus() != SendStatus.SEND_OK) {
            String status = sendResult == null ? "null" : String.valueOf(sendResult.getSendStatus());
            throw new IllegalStateException("群发分片投递MQ状态异常: batchNo=" + batchNo + ", status=" + status);
        }

        stats.recordDispatchedBatch(items.size());
        batchTaskStateStore.updateProgress(taskId, stats);
    }

    private Path stageUploadToTempFile(String taskId, MultipartFile file) {
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("notify-batch-" + taskId + "-", ".csv");
            try (InputStream in = file.getInputStream();
                 OutputStream out = Files.newOutputStream(tempFile)) {
                in.transferTo(out);
            }
            return tempFile;
        } catch (IOException ex) {
            deleteQuietly(tempFile);
            log.error("暂存人群包上传文件失败: taskId={}", taskId, ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR, "暂存人群包文件失败");
        }
    }

    private boolean sendCancelBroadcast(TaskCancelEvent event) {
        try {
            SendResult sendResult = rocketMQTemplate.syncSend(MqTopics.TASK_CANCEL, event);
            if (sendResult != null && sendResult.getSendStatus() == SendStatus.SEND_OK) {
                log.info("群发任务撤回广播投递成功: taskId={}, msgId={}",
                        event.getTaskId(), sendResult.getMsgId());
                return true;
            }
            String status = sendResult == null ? "null" : String.valueOf(sendResult.getSendStatus());
            log.error("[ALERT] 群发任务撤回广播投递状态异常，已落盘 Redis 撤回标记将由消费端短缓存过期后兜底收敛: "
                            + "taskId={}, sendStatus={}",
                    event.getTaskId(), status);
            return false;
        } catch (RuntimeException ex) {
            log.error("[ALERT] 群发任务撤回广播投递失败，已落盘 Redis 撤回标记将由消费端短缓存过期后兜底收敛: "
                            + "taskId={}, error={}",
                    event.getTaskId(), ex.getMessage(), ex);
            return false;
        }
    }

    private void safeMarkCancelledStatus(String taskId) {
        try {
            batchTaskStateStore.markCancelledStatus(taskId);
        } catch (RuntimeException ex) {
            log.warn("更新群发任务状态为 CANCELLED 失败（Redis 撤回标记已生效）: taskId={}, error={}",
                    taskId, ex.getMessage());
        }
    }

    private void safeMarkFailed(String taskId, BatchTaskStats stats, String reason) {
        try {
            batchTaskStateStore.markFailed(taskId, stats, reason);
        } catch (RuntimeException ex) {
            log.error("回写群发任务失败状态异常: taskId={}", taskId, ex);
        }
        safePersistTaskSnapshot(taskId, BatchTaskStatus.FAILED.name(), stats,
                FailReasonHelper.truncate(reason, FailReasonHelper.MAX_FAIL_REASON_LENGTH));
    }

    private boolean existsInDb(String taskId) {
        if (msgBatchTaskMapper == null) {
            return false;
        }
        try {
            return msgBatchTaskMapper.selectByTaskId(taskId) != null;
        } catch (RuntimeException ex) {
            log.warn("查询群发任务 DB 元数据失败: taskId={}, error={}", taskId, ex.getMessage());
            return false;
        }
    }

    private void safeInsertTaskMetadata(String taskId, String templateCode, String fileName) {
        if (msgBatchTaskMapper == null) {
            return;
        }
        try {
            String safeFileName = FailReasonHelper.truncate(fileName, 255);
            msgBatchTaskMapper.insert(MsgBatchTask.builder()
                    .taskId(taskId)
                    .templateCode(templateCode)
                    .fileName(safeFileName)
                    .status(BatchTaskStatus.RUNNING.name())
                    .totalLines(0L)
                    .validCount(0L)
                    .invalidCount(0L)
                    .blacklistedCount(0L)
                    .dispatchedBatches(0)
                    .dispatchedItems(0L)
                    .build());
        } catch (RuntimeException ex) {
            log.warn("写入群发任务 DB 元数据失败（不影响主投递流程）: taskId={}, error={}", taskId, ex.getMessage());
        }
    }

    private void safePersistTaskSnapshot(String taskId, String status, BatchTaskStats stats, String failReason) {
        if (msgBatchTaskMapper == null) {
            return;
        }
        try {
            msgBatchTaskMapper.updateTaskSnapshot(
                    taskId,
                    status,
                    stats.getTotalLines(),
                    stats.getValidCount(),
                    stats.getInvalidCount(),
                    stats.getBlacklistedCount(),
                    (int) stats.getDispatchedBatches(),
                    stats.getDispatchedItems(),
                    failReason);
        } catch (RuntimeException ex) {
            log.warn("回写群发任务 DB 终态快照失败: taskId={}, status={}, error={}", taskId, status, ex.getMessage());
        }
    }

    private void safePersistCancelled(String taskId, LocalDateTime cancelledAt) {
        if (msgBatchTaskMapper == null) {
            return;
        }
        try {
            msgBatchTaskMapper.markCancelled(taskId, cancelledAt);
        } catch (RuntimeException ex) {
            log.warn("回写群发任务 DB 撤回时间失败: taskId={}, error={}", taskId, ex.getMessage());
        }
    }

    private void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            log.warn("清理群发临时文件失败: path={}", path, ex);
        }
    }

    private String generateTaskId() {
        return TASK_ID_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }

    private String generateMessageId() {
        return MESSAGE_ID_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }
}
