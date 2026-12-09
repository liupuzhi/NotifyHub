package com.notifyhub.core.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.messaging.Message;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 事务消息的本地事务监听器：把「写初始流水」作为本地事务与半消息提交绑定。
 *
 * <p>发送方只负责发半消息，真正写 {@code msg_record(status=10)} 发生在这里。
 * <ul>
 *   <li>本地事务提交成功返回 {@code COMMIT} 让消费者可见；</li>
 *   <li>明确确定未落盘的异常（唯一键冲突、数据完整性/SQL 语法错误）返回 {@code ROLLBACK}；</li>
 *   <li>提交阶段网络断连/超时等不确定异常返回 {@code UNKNOWN} 交由回查裁决，防止 DB 已提交却误毁半消息；</li>
 *   <li>回查未查到记录时若仍在慢提交宽限窗口内，先返回 {@code UNKNOWN}，超窗后再返回 {@code ROLLBACK}。</li>
 * </ul>
 * </p>
 */
@Slf4j
@RocketMQTransactionListener
@RequiredArgsConstructor
public class MsgRecordTransactionListener implements RocketMQLocalTransactionListener {

    private static final String ROCKETMQ_BORN_TIMESTAMP_HEADER =
            RocketMQHeaders.PREFIX + RocketMQHeaders.BORN_TIMESTAMP;

    private final MsgRecordMapper msgRecordMapper;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final StatusReaperProperties statusProperties;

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
        } catch (DataIntegrityViolationException
                 | InvalidDataAccessApiUsageException
                 | BadSqlGrammarException
                 | IllegalArgumentException ex) {
            log.error("写初始流水触发确定性数据/参数异常，回滚半消息: messageId={}", task.getMessageId(), ex);
            return RocketMQLocalTransactionState.ROLLBACK;
        } catch (RuntimeException ex) {
            // 网络断连、提交响应超时等不确定异常下 MySQL 可能已提交，不得直接 ROLLBACK 销毁半消息
            log.error("写初始流水发生不确定异常，返回 UNKNOWN 交由事务回查裁决: messageId={}",
                    task.getMessageId(), ex);
            return RocketMQLocalTransactionState.UNKNOWN;
        }
    }

    /**
     * 本地事务回查。进程在回报提交状态前崩溃或本地事务返回 UNKNOWN 时，由 broker 回调本方法裁决。
     */
    @Override
    public RocketMQLocalTransactionState checkLocalTransaction(Message msg) {
        try {
            MessageDispatchTask task = objectMapper.readValue((byte[]) msg.getPayload(), MessageDispatchTask.class);
            boolean persisted = msgRecordMapper.selectByMessageId(task.getMessageId()) != null;
            if (persisted) {
                log.info("回查本地事务已落库，确认提交: messageId={}", task.getMessageId());
                return RocketMQLocalTransactionState.COMMIT;
            }

            Long bornMillis = resolveBornTimestamp(task, msg);
            long graceMillis = statusProperties.getTxCheckRollbackGraceSeconds() * 1000L;
            if (bornMillis != null && graceMillis > 0) {
                long ageMillis = System.currentTimeMillis() - bornMillis;
                if (ageMillis < graceMillis) {
                    log.warn("回查本地事务暂未查到流水但仍在宽限窗口内，返回 UNKNOWN 等待重查: "
                                    + "messageId={}, ageMs={}, graceMs={}",
                            task.getMessageId(), ageMillis, graceMillis);
                    return RocketMQLocalTransactionState.UNKNOWN;
                }
            }

            log.info("回查本地事务未落库，回滚半消息: messageId={}", task.getMessageId());
            return RocketMQLocalTransactionState.ROLLBACK;
        } catch (Exception ex) {
            log.error("回查本地事务状态失败", ex);
            return RocketMQLocalTransactionState.UNKNOWN;
        }
    }

    private Long resolveBornTimestamp(MessageDispatchTask task, Message msg) {
        if (task.getCreatedAtMillis() != null) {
            return task.getCreatedAtMillis();
        }
        if (msg == null || msg.getHeaders() == null) {
            return null;
        }
        Object header = msg.getHeaders().get(ROCKETMQ_BORN_TIMESTAMP_HEADER);
        if (header == null) {
            header = msg.getHeaders().get(RocketMQHeaders.BORN_TIMESTAMP);
        }
        if (header instanceof Number number) {
            return number.longValue();
        }
        if (header instanceof String str) {
            try {
                return Long.parseLong(str.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private void insertInitialRecord(MessageDispatchTask task) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(task.getMessageId())
                .bizId(task.getBizId())
                .templateCode(task.getTemplateCode())
                .channelType(task.getChannelType())
                .priority(task.getPriority())
                .receiver(task.getReceiver())
                .renderedContent(task.getRenderedContent())
                .status(MsgStatus.ACCEPTED)
                .expireTime(MessageDispatchTask.toLocalDateTime(task.getExpireAtMillis()))
                .build());
    }
}
