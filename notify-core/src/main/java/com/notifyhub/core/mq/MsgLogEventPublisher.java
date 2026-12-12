package com.notifyhub.core.mq;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.config.LogBusProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 统一流水状态事件投递器：将 {@link MsgLogEvent} 投递至 {@link MqTopics#MSG_LOG}。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MsgLogEventPublisher {

    /** RocketMQ 批量发送每片消息条数上限，避免单批超过 Broker 4MB 帧限制 */
    static final int MAX_BATCH_CHUNK_SIZE = 100;

    private final RocketMQTemplate rocketMQTemplate;
    private final LogBusProperties logBusProperties;

    /**
     * 同步投递单条流水状态事件；投递失败或状态异常时抛出 {@link BizException}。
     */
    public void publish(MsgLogEvent event) {
        SendResult result;
        try {
            result = rocketMQTemplate.syncSend(
                    MqTopics.MSG_LOG, buildMessage(event), resolveSendTimeoutMs());
        } catch (RuntimeException ex) {
            log.error("投递流水状态事件失败: messageId={}, vendorMsgId={}, status={}",
                    event.getMessageId(), event.getVendorMsgId(), event.getStatus(), ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR,
                    FailReasonHelper.normalize(ex.getMessage(), "投递流水状态事件失败"));
        }
        if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
            String sendStatus = result == null ? "null" : String.valueOf(result.getSendStatus());
            log.error("投递流水状态事件返回异常状态: messageId={}, status={}, sendStatus={}",
                    event.getMessageId(), event.getStatus(), sendStatus);
            throw new BizException(ErrorCode.SYSTEM_ERROR, "投递流水状态事件状态异常: " + sendStatus);
        }
    }

    /**
     * 尽力投递单条流水状态事件：失败仅输出 {@code [ALERT]} 告警而不抛异常。
     *
     * <p>用于供应商已受理或消费末次收敛后的上报路径，防止上报异常触发消息重投造成重复发短信。</p>
     */
    public boolean publishQuietly(MsgLogEvent event) {
        try {
            publish(event);
            return true;
        } catch (RuntimeException ex) {
            log.error("[ALERT] 上报流水状态事件失败（已抑制异常避免重复外发）: messageId={}, vendorCode={}, "
                            + "vendorMsgId={}, status={}, error={}",
                    event.getMessageId(), event.getVendorCode(), event.getVendorMsgId(),
                    event.getStatus(), ex.getMessage(), ex);
            return false;
        }
    }

    /**
     * 分片批量投递多条流水状态事件（用于群发撤回等批量状态上报场景）。
     */
    public void publishBatch(List<MsgLogEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        long timeoutMs = resolveSendTimeoutMs();
        for (int start = 0; start < events.size(); start += MAX_BATCH_CHUNK_SIZE) {
            int end = Math.min(events.size(), start + MAX_BATCH_CHUNK_SIZE);
            List<Message<MsgLogEvent>> chunk = new ArrayList<>(end - start);
            for (int i = start; i < end; i++) {
                chunk.add(buildMessage(events.get(i)));
            }
            SendResult result;
            try {
                result = rocketMQTemplate.syncSend(MqTopics.MSG_LOG, chunk, timeoutMs);
            } catch (RuntimeException ex) {
                log.error("批量投递流水状态事件失败: chunkSize={}, offset={}", chunk.size(), start, ex);
                throw new BizException(ErrorCode.SYSTEM_ERROR,
                        FailReasonHelper.normalize(ex.getMessage(), "批量投递流水状态事件失败"));
            }
            if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
                String sendStatus = result == null ? "null" : String.valueOf(result.getSendStatus());
                log.error("批量投递流水状态事件返回异常状态: chunkSize={}, offset={}, sendStatus={}",
                        chunk.size(), start, sendStatus);
                throw new BizException(ErrorCode.SYSTEM_ERROR, "批量投递流水状态事件状态异常: " + sendStatus);
            }
        }
    }

    /**
     * 延迟重投单条流水状态事件（供 5.2 LogArchiveConsumer 处理跨批次乱序兜底复用）。
     */
    public void publishDelayed(MsgLogEvent event, int delayLevel) {
        SendResult result;
        try {
            result = rocketMQTemplate.syncSend(
                    MqTopics.MSG_LOG, buildMessage(event), resolveSendTimeoutMs(), delayLevel);
        } catch (RuntimeException ex) {
            log.error("延迟重投流水状态事件失败: messageId={}, status={}, delayLevel={}",
                    event.getMessageId(), event.getStatus(), delayLevel, ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR,
                    FailReasonHelper.normalize(ex.getMessage(), "延迟重投流水状态事件失败"));
        }
        if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
            String sendStatus = result == null ? "null" : String.valueOf(result.getSendStatus());
            throw new BizException(ErrorCode.SYSTEM_ERROR, "延迟重投流水状态事件状态异常: " + sendStatus);
        }
    }

    private Message<MsgLogEvent> buildMessage(MsgLogEvent event) {
        MessageBuilder<MsgLogEvent> builder = MessageBuilder.withPayload(event);
        String key = resolveMessageKey(event);
        if (key != null) {
            builder.setHeader(RocketMQHeaders.KEYS, key);
        }
        return builder.build();
    }

    private String resolveMessageKey(MsgLogEvent event) {
        if (StringUtils.hasText(event.getMessageId())) {
            return event.getMessageId().trim();
        }
        if (StringUtils.hasText(event.getVendorMsgId())) {
            return event.getVendorMsgId().trim();
        }
        return null;
    }

    private long resolveSendTimeoutMs() {
        return Math.max(500L, logBusProperties.getSendTimeoutMs());
    }
}
