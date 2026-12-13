package com.notifyhub.core.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.LogBusProperties;
import com.notifyhub.core.mq.LogArchiveBatchProcessor;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.MsgLogEvent;
import org.apache.rocketmq.client.consumer.DefaultLitePullConsumer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.LifecycleProcessor;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link LogArchiveConsumer} 单元测试：验证批量拉取配置、100 条/500ms 双触发攒批、精确位点提交、
 * 毒消息隔离、落库失败退避不丢消息、位点提交失败自动补提、优雅停机排空及条件装配开关。
 */
class LogArchiveConsumerTest {

    private static final String BROKER = "broker-a";
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldConfigureLitePullConsumerWithManualCommitAndBatchSettings() {
        LogBusProperties props = new LogBusProperties();
        props.setArchiveConsumerGroup("notify-core-log-archive-custom");
        props.setArchivePullBatchSize(32);
        props.setArchivePollTimeoutMs(100L);

        DefaultLitePullConsumer consumer = LogArchiveConsumer.createLitePullConsumer(props, "127.0.0.1:9876");

        assertEquals("notify-core-log-archive-custom", consumer.getConsumerGroup());
        assertEquals("127.0.0.1:9876", consumer.getNamesrvAddr());
        assertFalse(consumer.isAutoCommit(), "必须关闭自动提交，确保先落库后手动提交位点");
        assertEquals(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET, consumer.getConsumeFromWhere());
        assertEquals(32, consumer.getPullBatchSize());
        assertEquals(100L, consumer.getPollTimeoutMillis());
        assertEquals(LogArchiveConsumer.TOPIC_METADATA_CHECK_INTERVAL_MS,
                consumer.getTopicMetadataCheckIntervalMillis());
    }

    @Test
    void shouldFlushExactBatchSizeAt100AndFlushRemainderAfter500ms() throws Exception {
        LogBusProperties props = defaultProps();
        AtomicLong clockNanos = new AtomicLong(0L);
        List<List<MsgLogEvent>> flushedBatches = new ArrayList<>();
        StubPullClient pullClient = new StubPullClient();

        // 4 轮各拉 32 条（前 3 轮来自 q0 偏移 0..95，第 4 轮来自 q1 偏移 0..31，共 128 条）
        pullClient.enqueuePoll(buildMessages(0, 0, 32));
        pullClient.enqueuePoll(buildMessages(0, 32, 32));
        pullClient.enqueuePoll(buildMessages(0, 64, 32));
        pullClient.enqueuePoll(buildMessages(1, 0, 32));

        LogArchiveConsumer consumer = new LogArchiveConsumer(
                props, flushedBatches::add, objectMapper, pullClient, clockNanos::get, ms -> {
        });

        // 前 3 轮分别 32 / 64 / 96 条，未满 100 且未到 500ms，不触发刷盘与位点提交
        consumer.stepOnce();
        clockNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(100));
        consumer.stepOnce();
        clockNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(100));
        consumer.stepOnce();

        assertEquals(96, consumer.getBufferedValidCount());
        assertTrue(flushedBatches.isEmpty());
        assertTrue(pullClient.committedSnapshots.isEmpty());

        // 第 4 轮合入 32 条后共 128 条：立即按 100 条精准切片刷盘，只提交前 100 条对应位点（q0=96, q1=4）
        clockNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(50));
        consumer.stepOnce();

        assertEquals(1, flushedBatches.size());
        assertEquals(100, flushedBatches.get(0).size());
        assertEquals(28, consumer.getBufferedValidCount());
        assertEquals(1, pullClient.committedSnapshots.size());
        assertEquals(Map.of(queue(0), 96L, queue(1), 4L), pullClient.committedSnapshots.get(0));

        // 剩余 28 条于 t=250ms 到达；推进到 t=720ms（距 250ms 已过 470ms）时动态 poll 超时应收缩到 30ms
        clockNanos.set(TimeUnit.MILLISECONDS.toNanos(720));
        consumer.stepOnce();
        assertEquals(1, flushedBatches.size());
        assertEquals(30L, pullClient.lastPollTimeoutMs());

        // 推进到 t=750ms（已满 500ms 窗口）：按时间触发刷盘剩余 28 条并提交 q1=32
        clockNanos.set(TimeUnit.MILLISECONDS.toNanos(750));
        consumer.stepOnce();

        assertEquals(2, flushedBatches.size());
        assertEquals(28, flushedBatches.get(1).size());
        assertEquals(0, consumer.getBufferedValidCount());
        assertEquals(Map.of(queue(1), 32L), pullClient.committedSnapshots.get(1));

        LogArchiveConsumer.ArchiveStats stats = consumer.snapshotStats();
        assertEquals(128, stats.pulledMessages());
        assertEquals(2, stats.flushedBatches());
        assertEquals(128, stats.flushedEvents());
        assertEquals(1, stats.sizeTriggeredFlushes());
        assertEquals(1, stats.timeTriggeredFlushes());
    }

    @Test
    void shouldSliceLargeSinglePollIntoFixed100EventBatches() throws Exception {
        LogBusProperties props = defaultProps();
        AtomicLong clockNanos = new AtomicLong(0L);
        List<List<MsgLogEvent>> flushedBatches = new ArrayList<>();
        StubPullClient pullClient = new StubPullClient();
        pullClient.enqueuePoll(buildMessages(0, 0, 230));

        LogArchiveConsumer consumer = new LogArchiveConsumer(
                props, flushedBatches::add, objectMapper, pullClient, clockNanos::get, ms -> {
        });

        consumer.stepOnce();

        assertEquals(2, flushedBatches.size());
        assertEquals(100, flushedBatches.get(0).size());
        assertEquals(100, flushedBatches.get(1).size());
        assertEquals(30, consumer.getBufferedValidCount());
        assertEquals(List.of(
                Map.of(queue(0), 100L),
                Map.of(queue(0), 200L)
        ), pullClient.committedSnapshots);
    }

    @Test
    void shouldIsolatePoisonMessagesWhileAdvancingOffsetsAndAcceptVendorMsgIdOnlyCallback() throws Exception {
        LogBusProperties props = defaultProps();
        props.setArchiveBatchSize(10);
        AtomicLong clockNanos = new AtomicLong(0L);
        List<List<MsgLogEvent>> flushedBatches = new ArrayList<>();
        StubPullClient pullClient = new StubPullClient();

        MessageExt malformedJson = rawMessage(0, 0, "{not-valid-json");
        MessageExt missingIds = jsonMessage(0, 1, MsgLogEvent.builder()
                .eventType(MsgLogEvent.TYPE_TRANSITION)
                .status(MsgStatus.DELIVERED)
                .build());
        MessageExt missingStatus = jsonMessage(0, 2, MsgLogEvent.builder()
                .eventType(MsgLogEvent.TYPE_TRANSITION)
                .messageId("MSG_NO_STATUS")
                .build());
        // 仅携带 vendorMsgId 的回执事件属于合法日志事件（与 V5 回调接口约定一致）
        MessageExt vendorMsgIdOnly = jsonMessage(0, 3,
                MsgLogEvent.delivered(null, "VENDOR_B", "VB_ONLY_1"));

        pullClient.enqueuePoll(List.of(malformedJson, missingIds, missingStatus, vendorMsgIdOnly));

        LogArchiveConsumer consumer = new LogArchiveConsumer(
                props, flushedBatches::add, objectMapper, pullClient, clockNanos::get, ms -> {
        });

        consumer.stepOnce();
        clockNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(500));
        consumer.stepOnce();

        assertEquals(1, flushedBatches.size());
        assertEquals(1, flushedBatches.get(0).size());
        assertEquals("VB_ONLY_1", flushedBatches.get(0).get(0).getVendorMsgId());
        assertEquals(Map.of(queue(0), 4L), pullClient.committedSnapshots.get(0));
        assertEquals(3, consumer.snapshotStats().skippedPoisonMessages());

        // 全毒消息批次不应调用落库处理器，但必须推进位点防止死循环重放
        pullClient.enqueuePoll(List.of(rawMessage(0, 4, "bad1"), rawMessage(0, 5, "bad2")));
        consumer.stepOnce();
        clockNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(500));
        consumer.stepOnce();

        assertEquals(1, flushedBatches.size(), "全毒消息批次不得触发空落库调用");
        assertEquals(Map.of(queue(0), 6L), pullClient.committedSnapshots.get(1));
        assertEquals(5, consumer.snapshotStats().skippedPoisonMessages());
    }

    @Test
    void shouldRetainBatchAndRetryWithExponentialBackoffWithoutCommittingOnFlushFailure() throws Exception {
        LogBusProperties props = defaultProps();
        props.setArchiveBatchSize(3);
        props.setArchiveFlushRetryBackoffMs(500L);
        props.setArchiveMaxFlushRetryBackoffMs(2000L);

        AtomicLong clockNanos = new AtomicLong(0L);
        List<Long> sleepHistory = new ArrayList<>();
        AtomicInteger attempts = new AtomicInteger();
        List<List<MsgLogEvent>> persisted = new ArrayList<>();

        LogArchiveBatchProcessor flakyProcessor = events -> {
            if (attempts.incrementAndGet() <= 2) {
                throw new IllegalStateException("MySQL transient error #" + attempts.get());
            }
            persisted.add(events);
        };

        StubPullClient pullClient = new StubPullClient();
        pullClient.enqueuePoll(buildMessages(0, 10, 3));

        LogArchiveConsumer consumer = new LogArchiveConsumer(
                props, flakyProcessor, objectMapper, pullClient, clockNanos::get, sleepHistory::add);

        // 第 1 次刷盘失败：不提交位点、本地保留 3 条、退避 500ms
        consumer.stepOnce();
        assertEquals(3, consumer.getBufferedValidCount());
        assertTrue(pullClient.committedSnapshots.isEmpty());
        assertEquals(List.of(500L), sleepHistory);

        // 第 2 次重试仍失败：不拉新消息、不提交位点、指数退避 1000ms
        consumer.stepOnce();
        assertEquals(1, pullClient.pollCount.get(), "刷盘失败重试期间不应继续向 Broker 拉取新消息");
        assertEquals(3, consumer.getBufferedValidCount());
        assertTrue(pullClient.committedSnapshots.isEmpty());
        assertEquals(List.of(500L, 1000L), sleepHistory);

        // 第 3 次重试成功：同一批 3 条落库并精确提交位点 13
        consumer.stepOnce();
        assertEquals(0, consumer.getBufferedValidCount());
        assertEquals(1, persisted.size());
        assertEquals(3, persisted.get(0).size());
        assertEquals(Map.of(queue(0), 13L), pullClient.committedSnapshots.get(0));
        assertEquals(2, consumer.snapshotStats().flushFailures());
    }

    @Test
    void shouldRetryPendingOffsetCommitWithoutRewritingDatabaseWhenBrokerCommitFailsOnce() throws Exception {
        LogBusProperties props = defaultProps();
        props.setArchiveBatchSize(2);
        AtomicLong clockNanos = new AtomicLong(0L);
        AtomicInteger dbWrites = new AtomicInteger();
        StubPullClient pullClient = new StubPullClient();
        pullClient.failNextCommit.set(true);
        pullClient.enqueuePoll(buildMessages(0, 20, 2));

        LogArchiveConsumer consumer = new LogArchiveConsumer(
                props, events -> dbWrites.incrementAndGet(), objectMapper, pullClient, clockNanos::get, ms -> {
        });

        // 首次落库成功但位点提交失败：缓冲已清空，避免重复写库
        consumer.stepOnce();
        assertEquals(1, dbWrites.get());
        assertEquals(0, consumer.getBufferedValidCount());
        assertTrue(pullClient.committedSnapshots.isEmpty());

        // 下一轮自动补交挂起位点，且不再重复写库
        consumer.stepOnce();
        assertEquals(1, dbWrites.get());
        assertEquals(List.of(Map.of(queue(0), 22L)), pullClient.committedSnapshots);
    }

    @Test
    void shouldDrainBufferedEventsAndCommitOffsetsOnGracefulSmartLifecycleStop() throws Exception {
        LogBusProperties props = defaultProps();
        props.setArchiveBatchSize(100);
        props.setArchiveFlushIntervalMs(60_000L);
        props.setArchivePollTimeoutMs(20L);
        props.setArchiveShutdownTimeoutMs(3000L);

        CountDownLatch pulledLatch = new CountDownLatch(1);
        List<List<MsgLogEvent>> flushed = new CopyOnWriteArrayList<>();
        StubPullClient pullClient = new StubPullClient();
        pullClient.enqueuePoll(buildMessages(0, 0, 5));
        pullClient.onAfterNonEmptyPoll = pulledLatch::countDown;

        LogArchiveConsumer consumer = new LogArchiveConsumer(
                props, flushed::add, objectMapper, pullClient, System::nanoTime, null);

        consumer.start();
        assertTrue(consumer.isRunning());
        assertTrue(pulledLatch.await(2, TimeUnit.SECONDS), "工作线程应尽快拉取消息入本地缓冲");

        // 未满 100 条且未满 60s，不应提前刷盘
        assertTrue(flushed.isEmpty());

        // 优雅停机：自动排空剩余 5 条、提交位点并关闭底层客户端
        AtomicBoolean callbackInvoked = new AtomicBoolean(false);
        consumer.stop(() -> callbackInvoked.set(true));

        assertTrue(callbackInvoked.get());
        assertFalse(consumer.isRunning());
        assertTrue(pullClient.started.get());
        assertTrue(pullClient.shutdownCalled.get());
        assertEquals(1, flushed.size());
        assertEquals(5, flushed.get(0).size());
        assertEquals(Map.of(queue(0), 5L), pullClient.committedSnapshots.get(0));
        assertEquals(1, consumer.snapshotStats().shutdownTriggeredFlushes());
    }

    @Test
    void shouldKeepOffsetsUncommittedWhenShutdownDrainFails() throws Exception {
        LogBusProperties props = defaultProps();
        props.setArchiveBatchSize(10);
        AtomicLong clockNanos = new AtomicLong(0L);
        StubPullClient pullClient = new StubPullClient();
        pullClient.enqueuePoll(buildMessages(0, 50, 4));

        LogArchiveConsumer consumer = new LogArchiveConsumer(
                props,
                events -> {
                    throw new IllegalStateException("DB down during shutdown");
                },
                objectMapper,
                pullClient,
                clockNanos::get,
                ms -> {
                });

        consumer.stepOnce();
        assertEquals(4, consumer.getBufferedValidCount());

        consumer.drainOnShutdown();

        assertEquals(4, consumer.getBufferedValidCount());
        assertTrue(pullClient.committedSnapshots.isEmpty(), "停机排空落库失败时不得提交位点");
    }

    @Test
    void shouldRecoverAfterTransientPollExceptionWithoutLosingSubsequentMessages() throws Exception {
        LogBusProperties props = defaultProps();
        props.setArchiveBatchSize(2);
        props.setArchiveFlushRetryBackoffMs(500L);
        AtomicLong clockNanos = new AtomicLong(0L);
        List<Long> sleepHistory = new ArrayList<>();
        List<List<MsgLogEvent>> flushed = new ArrayList<>();
        StubPullClient pullClient = new StubPullClient();
        pullClient.failNextPoll.set(true);
        pullClient.enqueuePoll(buildMessages(0, 0, 2));

        LogArchiveConsumer consumer = new LogArchiveConsumer(
                props, flushed::add, objectMapper, pullClient, clockNanos::get, sleepHistory::add);

        // 首次拉取抛异常：吞掉并退避，不抛出终止工作线程
        consumer.stepOnce();
        assertTrue(flushed.isEmpty());
        assertEquals(List.of(500L), sleepHistory);

        // 下一轮拉取恢复正常，攒满 2 条刷盘并提交位点
        consumer.stepOnce();
        assertEquals(1, flushed.size());
        assertEquals(2, flushed.get(0).size());
        assertEquals(List.of(Map.of(queue(0), 2L)), pullClient.committedSnapshots);
    }

    @Test
    void shouldRegisterSpringBeanOnlyWhenBothConsumersAndLogBusAreEnabled() {
        LifecycleProcessor noOpLifecycleProcessor = new LifecycleProcessor() {
            @Override
            public void onRefresh() {
            }

            @Override
            public void onClose() {
            }

            @Override
            public void start() {
            }

            @Override
            public void stop() {
            }

            @Override
            public boolean isRunning() {
                return false;
            }
        };

        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean("lifecycleProcessor", LifecycleProcessor.class, () -> noOpLifecycleProcessor)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(LogBusProperties.class, LogBusProperties::new)
                .withBean(LogArchiveBatchProcessor.class, () -> events -> {
                })
                .withPropertyValues("rocketmq.name-server=127.0.0.1:9876")
                .withUserConfiguration(LogArchiveConsumer.class);

        runner.withPropertyValues("notify.mq.consumers-enabled=true", "notify.log-bus.enabled=false")
                .run(ctx -> assertFalse(ctx.containsBean("logArchiveConsumer")));

        runner.withPropertyValues("notify.mq.consumers-enabled=false", "notify.log-bus.enabled=true")
                .run(ctx -> assertFalse(ctx.containsBean("logArchiveConsumer")));

        runner.withPropertyValues("notify.mq.consumers-enabled=false", "notify.log-bus.enabled=false")
                .run(ctx -> assertFalse(ctx.containsBean("logArchiveConsumer")));

        runner.withPropertyValues("notify.mq.consumers-enabled=true", "notify.log-bus.enabled=true")
                .run(ctx -> {
                    assertTrue(ctx.containsBean("logArchiveConsumer"));
                    LogArchiveConsumer bean = ctx.getBean(LogArchiveConsumer.class);
                    assertEquals(LogArchiveConsumer.LIFECYCLE_PHASE, bean.getPhase());
                    assertTrue(bean.isAutoStartup());
                });
    }

    private LogBusProperties defaultProps() {
        LogBusProperties props = new LogBusProperties();
        props.setArchiveBatchSize(100);
        props.setArchiveFlushIntervalMs(500L);
        props.setArchivePullBatchSize(32);
        props.setArchivePollTimeoutMs(100L);
        props.setArchiveFlushRetryBackoffMs(500L);
        props.setArchiveMaxFlushRetryBackoffMs(5000L);
        return props;
    }

    private MessageQueue queue(int queueId) {
        return new MessageQueue(MqTopics.MSG_LOG, BROKER, queueId);
    }

    private List<MessageExt> buildMessages(int queueId, long startOffset, int count) throws Exception {
        List<MessageExt> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            long offset = startOffset + i;
            MsgLogEvent event = MsgLogEvent.vendorAccepted(
                    "MSG_Q" + queueId + "_" + offset, "VENDOR_A", "VA_" + offset);
            result.add(jsonMessage(queueId, offset, event));
        }
        return result;
    }

    private MessageExt jsonMessage(int queueId, long offset, MsgLogEvent event) throws Exception {
        return rawMessage(queueId, offset, objectMapper.writeValueAsString(event));
    }

    private MessageExt rawMessage(int queueId, long offset, String body) {
        MessageExt msg = new MessageExt();
        msg.setTopic(MqTopics.MSG_LOG);
        msg.setBrokerName(BROKER);
        msg.setQueueId(queueId);
        msg.setQueueOffset(offset);
        msg.setMsgId("RMQ_" + queueId + "_" + offset);
        msg.setBody(body.getBytes(StandardCharsets.UTF_8));
        return msg;
    }

    private static final class StubPullClient implements LogArchiveConsumer.PullClient {

        private final Queue<List<MessageExt>> pollResponses = new ArrayDeque<>();
        private final List<Long> pollTimeouts = new CopyOnWriteArrayList<>();
        private final List<Map<MessageQueue, Long>> committedSnapshots = new CopyOnWriteArrayList<>();
        private final AtomicBoolean started = new AtomicBoolean(false);
        private final AtomicBoolean shutdownCalled = new AtomicBoolean(false);
        private final AtomicBoolean failNextCommit = new AtomicBoolean(false);
        private final AtomicBoolean failNextPoll = new AtomicBoolean(false);
        private final AtomicInteger pollCount = new AtomicInteger();
        private volatile Runnable onAfterNonEmptyPoll;

        void enqueuePoll(List<MessageExt> batch) {
            synchronized (pollResponses) {
                pollResponses.add(batch);
            }
        }

        long lastPollTimeoutMs() {
            return pollTimeouts.get(pollTimeouts.size() - 1);
        }

        @Override
        public void start() {
            started.set(true);
        }

        @Override
        public List<MessageExt> poll(long timeoutMs) {
            pollCount.incrementAndGet();
            pollTimeouts.add(timeoutMs);
            if (failNextPoll.compareAndSet(true, false)) {
                throw new IllegalStateException("Broker poll timeout");
            }
            List<MessageExt> next;
            synchronized (pollResponses) {
                next = pollResponses.poll();
            }
            if (next != null && !next.isEmpty()) {
                Runnable hook = onAfterNonEmptyPoll;
                if (hook != null) {
                    hook.run();
                }
                return next;
            }
            // 在真实多线程测试中短暂让出 CPU，避免空轮询占满单核
            if (started.get() && timeoutMs > 0) {
                try {
                    Thread.sleep(Math.min(timeoutMs, 10L));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            return List.of();
        }

        @Override
        public void commit(Map<MessageQueue, Long> offsets) {
            if (failNextCommit.compareAndSet(true, false)) {
                throw new IllegalStateException("Broker commit timeout");
            }
            committedSnapshots.add(Map.copyOf(offsets));
        }

        @Override
        public void shutdown() {
            shutdownCalled.set(true);
        }
    }
}
