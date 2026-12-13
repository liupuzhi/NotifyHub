package com.notifyhub.core.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.config.LogBusProperties;
import com.notifyhub.core.mq.LogArchiveBatchProcessor;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.MsgLogEvent;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.consumer.DefaultLitePullConsumer;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * 消息流水异步归档消费者：订阅 {@link MqTopics#MSG_LOG}，通过 RocketMQ
 * {@link DefaultLitePullConsumer} 批量拉取并结合本地缓冲实现双条件攒批刷盘
 * （默认攒满 {@code 100} 条或首条等待超过 {@code 500ms} 触发一次刷盘）。
 *
 * <p>可靠性与一致性设计：</p>
 * <ul>
 *   <li>关闭自动提交（{@code autoCommit=false}），仅在 {@link LogArchiveBatchProcessor#archiveBatch}
 *       成功返回后才按切片精确提交各 {@link MessageQueue} 消费位点（{@code persist=true} 同步落盘至 Broker），
 *       避免「先 ACK 后落库」在进程崩溃或数据库抖动时丢失日志；</li>
 *   <li>刷盘失败时本地保留原批次并指数退避重试，既不丢消息也不持续拉取撑爆堆内存；</li>
 *   <li>无法反序列化或缺少核心标识的毒消息单条隔离告警，不阻塞整批归档，同时推进其位点避免死循环重放；</li>
 *   <li>通过 {@link SmartLifecycle} 在高阶段值启动/停机（晚于数据源与 MQ 生产者启动、早于其销毁），
 *       优雅停机时自动排空本地缓冲并提交剩余位点。</li>
 * </ul>
 */
@Slf4j
@Component
@ConditionalOnExpression("${notify.mq.consumers-enabled:true} and ${notify.log-bus.enabled:false}")
public class LogArchiveConsumer implements SmartLifecycle {

    /**
     * 高阶段值：确保在 DataSource、RocketMQTemplate 等基础组件完全就绪后启动，
     * 并在应用停机销毁连接池与生产者之前先完成本地缓冲排空。
     */
    static final int LIFECYCLE_PHASE = Integer.MAX_VALUE - 1000;

    /** 缩短主题元数据轮询间隔（默认 30s），避免首次自动建 Topic 时冷启动等待过长 */
    static final long TOPIC_METADATA_CHECK_INTERVAL_MS = 5000L;

    private static final String WORKER_THREAD_NAME = "notify-log-archive-worker";

    private final LogBusProperties logBusProperties;
    private final LogArchiveBatchProcessor batchProcessor;
    private final ObjectMapper objectMapper;
    private final PullClient pullClient;
    private final LongSupplier nanoClock;
    private final LongConsumer sleepAction;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Object sleepMonitor = new Object();
    private volatile Thread workerThread;

    /** 仅由单拉取工作线程持有与修改，无锁避免跨线程竞争并保证同队列位点严格单调 */
    private final Deque<BufferedEntry> buffer = new ArrayDeque<>();
    private int bufferedValidCount = 0;
    private final Map<MessageQueue, Long> pendingCommitOffsets = new HashMap<>();
    private int consecutiveFlushFailures = 0;

    private final AtomicLong pulledMessages = new AtomicLong();
    private final AtomicLong flushedBatches = new AtomicLong();
    private final AtomicLong flushedEvents = new AtomicLong();
    private final AtomicLong skippedPoisonMessages = new AtomicLong();
    private final AtomicLong flushFailures = new AtomicLong();
    private final AtomicLong sizeTriggeredFlushes = new AtomicLong();
    private final AtomicLong timeTriggeredFlushes = new AtomicLong();
    private final AtomicLong shutdownTriggeredFlushes = new AtomicLong();

    @Autowired
    public LogArchiveConsumer(LogBusProperties logBusProperties,
                              LogArchiveBatchProcessor batchProcessor,
                              ObjectMapper objectMapper,
                              @Value("${rocketmq.name-server}") String nameServer) {
        this(logBusProperties, batchProcessor, objectMapper,
                new RocketMqPullClient(createLitePullConsumer(logBusProperties, nameServer)),
                System::nanoTime, null);
    }

    LogArchiveConsumer(LogBusProperties logBusProperties,
                       LogArchiveBatchProcessor batchProcessor,
                       ObjectMapper objectMapper,
                       PullClient pullClient,
                       LongSupplier nanoClock,
                       LongConsumer sleepAction) {
        this.logBusProperties = Objects.requireNonNull(logBusProperties, "logBusProperties must not be null");
        this.batchProcessor = Objects.requireNonNull(batchProcessor, "batchProcessor must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.pullClient = Objects.requireNonNull(pullClient, "pullClient must not be null");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock must not be null");
        this.sleepAction = sleepAction != null ? sleepAction : this::waitInterruptiblyOnMonitor;
    }

    /**
     * 构造关闭自动提交、批量拉取模式的 {@link DefaultLitePullConsumer}。
     */
    static DefaultLitePullConsumer createLitePullConsumer(LogBusProperties props, String nameServer) {
        if (!StringUtils.hasText(nameServer)) {
            throw new IllegalArgumentException("rocketmq.name-server 不能为空");
        }
        String group = StringUtils.hasText(props.getArchiveConsumerGroup())
                ? props.getArchiveConsumerGroup().trim()
                : "notify-core-log-archive-group";
        DefaultLitePullConsumer consumer = new DefaultLitePullConsumer(group);
        consumer.setNamesrvAddr(nameServer.trim());
        consumer.setAutoCommit(false);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.setPullBatchSize(Math.max(1, props.getArchivePullBatchSize()));
        consumer.setPollTimeoutMillis(Math.max(10L, props.getArchivePollTimeoutMs()));
        consumer.setTopicMetadataCheckIntervalMillis(TOPIC_METADATA_CHECK_INTERVAL_MS);
        return consumer;
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            pullClient.start();
        } catch (Exception ex) {
            running.set(false);
            throw new IllegalStateException("启动日志归档消费者失败: topic=" + MqTopics.MSG_LOG, ex);
        }

        Thread thread = new Thread(this::runWorkerLoop, WORKER_THREAD_NAME);
        thread.setDaemon(false);
        this.workerThread = thread;
        thread.start();

        log.info("日志归档攒批消费者已启动: topic={}, group={}, batchSize={}, flushIntervalMs={}, pullBatchSize={}",
                MqTopics.MSG_LOG,
                logBusProperties.getArchiveConsumerGroup(),
                resolveBatchSize(),
                resolveFlushIntervalMs(),
                Math.max(1, logBusProperties.getArchivePullBatchSize()));
    }

    @Override
    public void stop() {
        boolean wasRunning = running.compareAndSet(true, false);
        Thread thread = this.workerThread;
        if (!wasRunning && thread == null) {
            return;
        }
        wakeUpBackoffWait();
        if (thread != null) {
            long waitMs = Math.max(500L, logBusProperties.getArchiveShutdownTimeoutMs());
            try {
                thread.join(waitMs);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            if (thread.isAlive()) {
                log.error("[ALERT] 日志归档消费者未在 {}ms 内完成停机排空，强制中断工作线程", waitMs);
                thread.interrupt();
                try {
                    thread.join(1000L);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            this.workerThread = null;
        }
        log.info("日志归档攒批消费者已停止: stats={}", snapshotStats());
    }

    @Override
    public void stop(Runnable callback) {
        try {
            stop();
        } finally {
            callback.run();
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return LIFECYCLE_PHASE;
    }

    private void runWorkerLoop() {
        try {
            while (running.get()) {
                stepOnce();
            }
        } catch (Throwable ex) {
            log.error("[ALERT] 日志归档攒批工作线程发生未预期异常退出", ex);
        } finally {
            try {
                drainOnShutdown();
            } finally {
                try {
                    pullClient.shutdown();
                } catch (RuntimeException ex) {
                    log.warn("关闭日志归档拉取客户端异常: error={}", ex.getMessage(), ex);
                }
            }
        }
    }

    /**
     * 执行单轮「检批刷盘 → 批量拉取 → 达阈即刷」循环步骤（包内可见便于确定性单元测试）。
     */
    void stepOnce() {
        int batchSize = resolveBatchSize();
        long flushIntervalNanos = TimeUnit.MILLISECONDS.toNanos(resolveFlushIntervalMs());

        tryCommitPendingOffsets();

        FlushTrigger preTrigger = evaluateFlushTrigger(batchSize, flushIntervalNanos);
        if (preTrigger != null) {
            if (!flushNextSlice(batchSize, preTrigger)) {
                backoffAfterFlushFailure();
            }
            return;
        }

        long pollWaitMs = computePollTimeoutMs(flushIntervalNanos);
        List<MessageExt> pulled = pollQuietly(pollWaitMs);
        if (pulled != null && !pulled.isEmpty()) {
            enqueuePolledMessages(pulled);
        }

        while (true) {
            FlushTrigger postTrigger = evaluateFlushTrigger(batchSize, flushIntervalNanos);
            if (postTrigger == null) {
                break;
            }
            if (!flushNextSlice(batchSize, postTrigger)) {
                backoffAfterFlushFailure();
                break;
            }
        }
    }

    /**
     * 停机前尽力排空本地剩余缓冲并提交已落库位点；若落库失败则保留未提交位点等待重启重放。
     */
    void drainOnShutdown() {
        int batchSize = resolveBatchSize();
        while (!buffer.isEmpty()) {
            if (!flushNextSlice(batchSize, FlushTrigger.SHUTDOWN)) {
                log.error("[ALERT] 停机排空阶段落库失败，剩余 {} 条未落库（含 {} 条有效事件），"
                                + "已保留未提交消费位点等待下次启动重放",
                        buffer.size(), bufferedValidCount);
                break;
            }
        }
        tryCommitPendingOffsets();
    }

    private FlushTrigger evaluateFlushTrigger(int batchSize, long flushIntervalNanos) {
        if (buffer.isEmpty()) {
            return null;
        }
        if (bufferedValidCount >= batchSize || buffer.size() >= batchSize) {
            return FlushTrigger.SIZE;
        }
        BufferedEntry oldest = buffer.peekFirst();
        if (oldest != null && (nanoClock.getAsLong() - oldest.arrivedNanos()) >= flushIntervalNanos) {
            return FlushTrigger.TIME;
        }
        return null;
    }

    private long computePollTimeoutMs(long flushIntervalNanos) {
        long maxPollMs = resolvePollTimeoutMs();
        if (buffer.isEmpty()) {
            return maxPollMs;
        }
        long elapsedNanos = Math.max(0L, nanoClock.getAsLong() - buffer.peekFirst().arrivedNanos());
        long remainingNanos = Math.max(0L, flushIntervalNanos - elapsedNanos);
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(remainingNanos);
        if (remainingMs <= 0L) {
            return 1L;
        }
        return Math.min(maxPollMs, remainingMs);
    }

    private List<MessageExt> pollQuietly(long timeoutMs) {
        try {
            return pullClient.poll(timeoutMs);
        } catch (RuntimeException ex) {
            log.error("拉取 {} 消息异常，短暂退避后重试: error={}", MqTopics.MSG_LOG, ex.getMessage(), ex);
            sleepAction.accept(resolveBaseRetryBackoffMs());
            return List.of();
        }
    }

    private void enqueuePolledMessages(List<MessageExt> messages) {
        long arrivedNanos = nanoClock.getAsLong();
        for (MessageExt msg : messages) {
            if (msg == null) {
                continue;
            }
            pulledMessages.incrementAndGet();
            MessageQueue mq = toMessageQueue(msg);
            long nextOffset = msg.getQueueOffset() + 1L;
            MsgLogEvent event = parseAndValidate(msg);
            if (event == null) {
                skippedPoisonMessages.incrementAndGet();
                buffer.addLast(new BufferedEntry(mq, nextOffset, null, arrivedNanos));
            } else {
                buffer.addLast(new BufferedEntry(mq, nextOffset, event, arrivedNanos));
                bufferedValidCount++;
            }
        }
    }

    private MsgLogEvent parseAndValidate(MessageExt msg) {
        MsgLogEvent event;
        try {
            event = MsgLogEvent.from(msg, objectMapper);
        } catch (RuntimeException ex) {
            log.error("[ALERT] 流水日志事件反序列化失败，已跳过毒消息: msgId={}, queueId={}, offset={}, error={}",
                    msg.getMsgId(), msg.getQueueId(), msg.getQueueOffset(), ex.getMessage(), ex);
            return null;
        }
        if (event == null
                || event.getStatus() == null
                || (!StringUtils.hasText(event.getMessageId()) && !StringUtils.hasText(event.getVendorMsgId()))) {
            log.error("[ALERT] 流水日志事件缺少关键标识或目标状态，已跳过毒消息: msgId={}, queueId={}, offset={}, event={}",
                    msg.getMsgId(), msg.getQueueId(), msg.getQueueOffset(), event);
            return null;
        }
        return event;
    }

    /**
     * 预览并刷盘队头一个切片（最多 {@code batchSize} 条有效事件）。
     * 落库成功前不移除缓冲、不提交位点；落库成功后立即移除切片并提交精确位点。
     */
    private boolean flushNextSlice(int batchSize, FlushTrigger trigger) {
        if (buffer.isEmpty()) {
            return true;
        }
        List<MsgLogEvent> events = new ArrayList<>(Math.min(batchSize, Math.max(1, bufferedValidCount)));
        Map<MessageQueue, Long> sliceOffsets = new HashMap<>();
        int entriesToConsume = 0;

        for (BufferedEntry entry : buffer) {
            if (events.size() >= batchSize) {
                break;
            }
            if (entry.event() == null && events.isEmpty() && entriesToConsume >= batchSize) {
                break;
            }
            entriesToConsume++;
            sliceOffsets.merge(entry.queue(), entry.nextOffset(), Math::max);
            if (entry.event() != null) {
                events.add(entry.event());
            }
        }

        if (!events.isEmpty()) {
            long startNanos = nanoClock.getAsLong();
            try {
                batchProcessor.archiveBatch(List.copyOf(events));
            } catch (RuntimeException ex) {
                consecutiveFlushFailures++;
                flushFailures.incrementAndGet();
                log.error("[ALERT] 流水日志攒批落库失败（位点未提交，本地保留批次重试）: trigger={}, batchSize={}, "
                                + "consecutiveFailures={}, error={}",
                        trigger, events.size(), consecutiveFlushFailures, ex.getMessage(), ex);
                return false;
            }
            long costMs = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, nanoClock.getAsLong() - startNanos));
            flushedBatches.incrementAndGet();
            flushedEvents.addAndGet(events.size());
            recordTriggerMetric(trigger);
            log.debug("流水日志攒批落库成功: trigger={}, events={}, entries={}, costMs={}",
                    trigger, events.size(), entriesToConsume, costMs);
        }

        for (int i = 0; i < entriesToConsume; i++) {
            BufferedEntry removed = buffer.pollFirst();
            if (removed != null && removed.event() != null) {
                bufferedValidCount--;
            }
        }
        consecutiveFlushFailures = 0;

        for (Map.Entry<MessageQueue, Long> entry : sliceOffsets.entrySet()) {
            pendingCommitOffsets.merge(entry.getKey(), entry.getValue(), Math::max);
        }
        tryCommitPendingOffsets();
        return true;
    }

    private void tryCommitPendingOffsets() {
        if (pendingCommitOffsets.isEmpty()) {
            return;
        }
        Map<MessageQueue, Long> snapshot = new HashMap<>(pendingCommitOffsets);
        try {
            pullClient.commit(snapshot);
            pendingCommitOffsets.clear();
        } catch (RuntimeException ex) {
            log.warn("流水日志落库成功但提交 RocketMQ 位点失败，将在下一周期自动重试: queues={}, error={}",
                    snapshot.size(), ex.getMessage(), ex);
        }
    }

    private void backoffAfterFlushFailure() {
        long baseMs = resolveBaseRetryBackoffMs();
        long maxMs = Math.max(baseMs, logBusProperties.getArchiveMaxFlushRetryBackoffMs());
        int shift = Math.min(Math.max(0, consecutiveFlushFailures - 1), 10);
        long delayMs = Math.min(maxMs, baseMs << shift);
        sleepAction.accept(delayMs);
    }

    private void waitInterruptiblyOnMonitor(long millis) {
        if (millis <= 0L) {
            return;
        }
        synchronized (sleepMonitor) {
            if (!running.get()) {
                return;
            }
            try {
                sleepMonitor.wait(millis);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void wakeUpBackoffWait() {
        synchronized (sleepMonitor) {
            sleepMonitor.notifyAll();
        }
    }

    private void recordTriggerMetric(FlushTrigger trigger) {
        switch (trigger) {
            case SIZE -> sizeTriggeredFlushes.incrementAndGet();
            case TIME -> timeTriggeredFlushes.incrementAndGet();
            case SHUTDOWN -> shutdownTriggeredFlushes.incrementAndGet();
        }
    }

    private MessageQueue toMessageQueue(MessageExt msg) {
        String topic = StringUtils.hasText(msg.getTopic()) ? msg.getTopic() : MqTopics.MSG_LOG;
        String brokerName = msg.getBrokerName() != null ? msg.getBrokerName() : "";
        return new MessageQueue(topic, brokerName, msg.getQueueId());
    }

    private int resolveBatchSize() {
        return Math.max(1, logBusProperties.getArchiveBatchSize());
    }

    private long resolveFlushIntervalMs() {
        return Math.max(1L, logBusProperties.getArchiveFlushIntervalMs());
    }

    private long resolvePollTimeoutMs() {
        return Math.max(10L, logBusProperties.getArchivePollTimeoutMs());
    }

    private long resolveBaseRetryBackoffMs() {
        return Math.max(50L, logBusProperties.getArchiveFlushRetryBackoffMs());
    }

    int getBufferedEntryCount() {
        return buffer.size();
    }

    int getBufferedValidCount() {
        return bufferedValidCount;
    }

    /**
     * 获取当前归档消费者运行统计快照（供监控排查与压测验收）。
     */
    public ArchiveStats snapshotStats() {
        return new ArchiveStats(
                pulledMessages.get(),
                flushedBatches.get(),
                flushedEvents.get(),
                skippedPoisonMessages.get(),
                flushFailures.get(),
                sizeTriggeredFlushes.get(),
                timeTriggeredFlushes.get(),
                shutdownTriggeredFlushes.get()
        );
    }

    enum FlushTrigger {
        SIZE,
        TIME,
        SHUTDOWN
    }

    private record BufferedEntry(MessageQueue queue, long nextOffset, MsgLogEvent event, long arrivedNanos) {
    }

    /**
     * 归档消费统计指标快照。
     */
    public record ArchiveStats(long pulledMessages,
                               long flushedBatches,
                               long flushedEvents,
                               long skippedPoisonMessages,
                               long flushFailures,
                               long sizeTriggeredFlushes,
                               long timeTriggeredFlushes,
                               long shutdownTriggeredFlushes) {
    }

    /**
     * RocketMQ 批量拉取客户端抽象（隔离网络客户端以支持高确定性单测）。
     */
    interface PullClient {

        void start() throws Exception;

        List<MessageExt> poll(long timeoutMs);

        void commit(Map<MessageQueue, Long> offsets);

        void shutdown();
    }

    private static final class RocketMqPullClient implements PullClient {

        private final DefaultLitePullConsumer consumer;

        private RocketMqPullClient(DefaultLitePullConsumer consumer) {
            this.consumer = consumer;
        }

        @Override
        public void start() throws MQClientException {
            consumer.subscribe(MqTopics.MSG_LOG, "*");
            consumer.start();
        }

        @Override
        public List<MessageExt> poll(long timeoutMs) {
            return consumer.poll(timeoutMs);
        }

        @Override
        public void commit(Map<MessageQueue, Long> offsets) {
            consumer.commit(offsets, true);
        }

        @Override
        public void shutdown() {
            consumer.shutdown();
        }
    }
}
