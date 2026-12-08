package com.notifyhub.core.mq;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 消费侧统一的外发失败处置，供各渠道消费者复用。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConsumerSendBridge {

    private final MessageDispatchExecutor dispatchExecutor;

    /**
     * 执行外发并处理失败，同时保证重复投递的消息被安全丢弃。
     *
     * <ul>
     *   <li>未抢到发送权（重复投递）：正常返回以 ACK，不重复发送</li>
     *   <li>成功：流水推进到 20，正常返回以 ACK</li>
     *   <li>结果未知（超时）：落 {@code 45} 并正常返回以 ACK，不再重投</li>
     *   <li>确定未送达且未耗尽重试：抛出异常，交由 RocketMQ 重投</li>
     *   <li>确定未送达且重试耗尽：落 {@code 40} 并正常返回以 ACK</li>
     * </ul>
     *
     * @param reconsumeTimes     当前消息已重投次数
     * @param lastReconsumeTime  最后一次投递对应的 reconsumeTimes
     * @param tag                日志用的渠道标识
     */
    public void dispatch(MessageDispatchTask task, int reconsumeTimes, int lastReconsumeTime, String tag) {
        try {
            boolean dispatched = dispatchExecutor.sendAndUpdate(task);
            if (!dispatched) {
                log.info("{}重复投递已跳过: messageId={}", tag, task.getMessageId());
            }
        } catch (RuntimeException ex) {
            handleFailure(task, ex, reconsumeTimes, lastReconsumeTime, tag);
        }
    }

    private void handleFailure(MessageDispatchTask task, RuntimeException ex,
                               int reconsumeTimes, int lastReconsumeTime, String tag) {
        String messageId = task.getMessageId();

        if (!MessageDispatchExecutor.isRetryable(ex)) {
            log.warn("{}结果未知，不再重投，等待回执确认: messageId={}, error={}",
                    tag, messageId, ex.getMessage());
            dispatchExecutor.markUnknown(messageId, ex.getMessage());
            return;
        }

        boolean exhausted = reconsumeTimes >= lastReconsumeTime;
        log.warn("{}外发失败: messageId={}, reconsumeTimes={}, exhausted={}, error={}",
                tag, messageId, reconsumeTimes, exhausted, ex.getMessage());
        if (exhausted) {
            int errorCode = ex instanceof BizException bizException
                    ? bizException.getCode()
                    : ErrorCode.SYSTEM_ERROR.getCode();
            dispatchExecutor.markFailed(messageId, ex.getMessage(), errorCode);
            log.error("[ALERT] 重试耗尽，已标记待人工处理: messageId={}, bizId={}, templateCode={}, "
                            + "errorCode={}, reconsumeTimes={}, reason={}",
                    messageId, task.getBizId(), task.getTemplateCode(),
                    errorCode, reconsumeTimes, ex.getMessage());
            return;
        }
        throw ex;
    }
}
