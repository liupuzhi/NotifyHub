package com.notifyhub.core.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.messaging.Message;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 事务消息的本地事务监听器：把「写初始流水」作为本地事务与半消息提交绑定。
 *
 * <p>发送方只负责发半消息，真正写 {@code msg_record(status=10)} 发生在这里。
 * 本地事务提交成功才返回 {@code COMMIT} 让消费者可见；重复 bizId 或写库失败返回
 * {@code ROLLBACK} 丢弃半消息。这样「有流水但没消息」和「有消息但没流水」两种
 * 单边状态都被 broker 的提交/回查裁决消除。</p>
 */
@Slf4j
@RocketMQTransactionListener
@RequiredArgsConstructor
public class MsgRecordTransactionListener implements RocketMQLocalTransactionListener {

    private final MsgRecordMapper msgRecordMapper;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    /**
     * 执行本地事务。commit 完成后才向 broker 回报 COMMIT，避免消息先于流水可见。
     */
    @Override
    public RocketMQLocalTransactionState executeLocalTransaction(Message msg, Object arg) {
        MessageDispatchTask task = (MessageDispatchTask) arg;
        try {
            transactionTemplate.executeWithoutResult(status -> insertInitialRecord(task));
            return RocketMQLocalTransactionState.COMMIT;
        } catch (DuplicateKeyException ex) {
            log.warn("触发数据库唯一索引冲突(重复bizId)，回滚半消息: bizId={}", task.getBizId());
            return RocketMQLocalTransactionState.ROLLBACK;
        } catch (RuntimeException ex) {
            log.error("写初始流水失败，回滚半消息: messageId={}", task.getMessageId(), ex);
            return RocketMQLocalTransactionState.ROLLBACK;
        }
    }

    /**
     * 本地事务回查。进程在回报提交状态前崩溃时，broker 会回调本方法按流水是否存在恢复提交/回滚。
     */
    @Override
    public RocketMQLocalTransactionState checkLocalTransaction(Message msg) {
        try {
            MessageDispatchTask task = objectMapper.readValue((byte[]) msg.getPayload(), MessageDispatchTask.class);
            boolean persisted = msgRecordMapper.selectByMessageId(task.getMessageId()) != null;
            log.info("回查本地事务: messageId={}, persisted={}", task.getMessageId(), persisted);
            return persisted
                    ? RocketMQLocalTransactionState.COMMIT
                    : RocketMQLocalTransactionState.ROLLBACK;
        } catch (Exception ex) {
            log.error("回查本地事务状态失败", ex);
            return RocketMQLocalTransactionState.UNKNOWN;
        }
    }

    private void insertInitialRecord(MessageDispatchTask task) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(task.getMessageId())
                .bizId(task.getBizId())
                .templateCode(task.getTemplateCode())
                .receiver(task.getReceiver())
                .renderedContent(task.getRenderedContent())
                .status(MsgStatus.ACCEPTED)
                .build());
    }
}
