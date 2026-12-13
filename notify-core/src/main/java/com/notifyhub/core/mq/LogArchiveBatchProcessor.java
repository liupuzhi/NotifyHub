package com.notifyhub.core.mq;

import java.util.List;

/**
 * 流水日志批次落库处理器（{@code LogArchiveConsumer} 与落库服务之间的解耦边界）。
 *
 * <p>消费语义契约：</p>
 * <ul>
 *   <li>传入的 {@code events} 非空且按拉取顺序排列，单批最大条数受 {@code notify.log-bus.archive-batch-size} 约束；</li>
 *   <li>本方法正常返回后，{@code LogArchiveConsumer} 才会手动向 RocketMQ 提交该批次对应的精确消费位点；</li>
 *   <li>若本方法抛出异常，消费位点不会被提交，消费者将在本地保留该批次并按退避策略重试刷盘，
 *       确保崩溃或数据库抖动期间日志零丢失（至少一次落库，由落库侧幂等与单向状态机兜底）。</li>
 * </ul>
 */
@FunctionalInterface
public interface LogArchiveBatchProcessor {

    /**
     * 批量处理并持久化一组消息流水状态事件。
     *
     * @param events 本次攒批收集到的有效 {@link MsgLogEvent} 列表（非空）
     */
    void archiveBatch(List<MsgLogEvent> events);
}
