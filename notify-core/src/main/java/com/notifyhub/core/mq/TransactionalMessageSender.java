package com.notifyhub.core.mq;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.FailReasonHelper;
import com.notifyhub.core.mapper.MsgRecordMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.LocalTransactionState;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.client.producer.TransactionSendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

/**
 * 以 RocketMQ 事务消息投递发送任务。
 *
 * <p>先发半消息，由 {@link MsgRecordTransactionListener} 在同一线程执行本地事务并回报
 * 提交/回滚状态。本地事务提交成功，半消息才对消费者可见，因此入口不再存在「流水已落库
 * 但消息未进入 MQ」的丢失窗口。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TransactionalMessageSender {

    private final RocketMQTemplate rocketMQTemplate;
    private final MsgRecordMapper msgRecordMapper;

    /**
     * 发送事务消息，本地事务结果决定消息是否提交。
     *
     * @throws BizException 半消息发送失败、本地事务回滚或事务状态无法确认时抛出
     */
    public void dispatch(String topic, MessageDispatchTask task) {
        String messageId = task.getMessageId();
        TransactionSendResult result;
        try {
            result = rocketMQTemplate.sendMessageInTransaction(
                    topic, MessageBuilder.withPayload(task).build(), task);
        } catch (RuntimeException ex) {
            log.error("消息投递MQ失败: messageId={}, topic={}", messageId, topic, ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR,
                    FailReasonHelper.normalize(ex.getMessage(), "消息投递MQ失败"));
        }

        if (result.getSendStatus() != SendStatus.SEND_OK) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "消息投递状态异常: " + result.getSendStatus());
        }

        switch (result.getLocalTransactionState()) {
            case COMMIT_MESSAGE:
                return;
            case ROLLBACK_MESSAGE:
                throw rollbackException(task);
            default:
                boolean persisted = false;
                try {
                    persisted = msgRecordMapper.selectByMessageId(messageId) != null;
                } catch (RuntimeException ex) {
                    log.error("本地事务状态未知且补查流水失败: messageId={}, error={}", messageId, ex.getMessage(), ex);
                    throw new BizException(ErrorCode.SYSTEM_ERROR, "消息投递事务状态未知");
                }
                if (persisted) {
                    log.warn("本地事务状态未知但流水已落库，按成功处理（半消息由事务回查提交）: messageId={}", messageId);
                    return;
                }
                log.error("本地事务状态未知且流水未落库: messageId={}", messageId);
                throw new BizException(ErrorCode.SYSTEM_ERROR, "消息投递事务状态未知");
        }
    }

    /**
     * 本地事务回滚时区分「重复 bizId」与其它写库失败，保证上游拿到正确的错误码。
     */
    private BizException rollbackException(MessageDispatchTask task) {
        if (msgRecordMapper.selectByBizId(task.getBizId()) != null) {
            return new BizException(ErrorCode.DUPLICATE_BIZ_ID);
        }
        return new BizException(ErrorCode.SYSTEM_ERROR, "本地流水写入失败，消息已回滚");
    }
}
