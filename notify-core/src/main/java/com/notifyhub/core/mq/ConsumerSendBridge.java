package com.notifyhub.core.mq;

import com.notifyhub.core.client.VendorCallException;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.config.StatusReaperProperties;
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
        boolean exhausted = reconsumeTimes >= lastReconsumeTime;
        try {
            // 末次重试失败不退回 10，直接保留 15 并在下方一步原子更新为 40，消除 15→10→40 两步撕裂
            boolean dispatched = dispatchExecutor.sendAndUpdate(task, !exhausted);
            if (!dispatched) {
                log.info("{}重复投递或已过期作废，已跳过: messageId={}", tag, task.getMessageId());
            }
        } catch (RuntimeException ex) {
            handleFailure(task, ex, reconsumeTimes, exhausted, tag);
        }
    }

    private void handleFailure(MessageDispatchTask task, RuntimeException ex,
                               int reconsumeTimes, boolean exhausted, String tag) {
        String messageId = task.getMessageId();

        if (!MessageDispatchExecutor.isRetryable(ex)) {
            String vendorCode = ex instanceof VendorCallException vce ? vce.getVendorCode() : null;
            log.warn("{}结果未知，不再重投，等待回执或主动反查确认: messageId={}, vendorCode={}, error={}",
                    tag, messageId, vendorCode, ex.getMessage());
            try {
                dispatchExecutor.markUnknown(messageId, vendorCode, ex.getMessage());
            } catch (RuntimeException dbEx) {
                log.error("[ALERT] 结果未知回写 45 失败，状态保持 15 交由扫尾兜底: messageId={}, vendorCode={}, error={}",
                        messageId, vendorCode, dbEx.getMessage(), dbEx);
            }
            return;
        }

        log.warn("{}外发失败: messageId={}, reconsumeTimes={}, exhausted={}, error={}",
                tag, messageId, reconsumeTimes, exhausted, ex.getMessage());
        if (exhausted) {
            int errorCode = ex instanceof BizException bizException
                    ? bizException.getCode()
                    : ErrorCode.SYSTEM_ERROR.getCode();
            boolean autoRetryEligible = StatusReaperProperties.isAutoRetryEligible(
                    task.getChannelType(), task.getPriority());
            try {
                dispatchExecutor.markFailed(task, ex.getMessage(), errorCode);
            } catch (RuntimeException dbEx) {
                log.error("[ALERT] 末次重试失败后一步落库 40 异常，状态保持 15 交由扫尾兜底: "
                                + "messageId={}, bizId={}, errorCode={}, error={}",
                        messageId, task.getBizId(), errorCode, dbEx.getMessage(), dbEx);
            }
            if (autoRetryEligible) {
                log.warn("[ALERT] 重试耗尽，已落库 40 并排入后台阶梯自动重投（超上限或过期则放弃）: "
                                + "messageId={}, bizId={}, templateCode={}, channelType={}, priority={}, "
                                + "errorCode={}, reconsumeTimes={}, reason={}",
                        messageId, task.getBizId(), task.getTemplateCode(), task.getChannelType(),
                        task.getPriority(), errorCode, reconsumeTimes, ex.getMessage());
            } else {
                log.error("[ALERT] 高优消息重试耗尽已直接丢弃不再补发: messageId={}, bizId={}, templateCode={}, "
                                + "errorCode={}, reconsumeTimes={}, reason={}",
                        messageId, task.getBizId(), task.getTemplateCode(),
                        errorCode, reconsumeTimes, ex.getMessage());
            }
            return;
        }
        throw ex;
    }
}
