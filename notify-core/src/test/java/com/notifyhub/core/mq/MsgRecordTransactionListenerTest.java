package com.notifyhub.core.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MsgRecordTransactionListenerTest {

    @Autowired
    private MsgRecordTransactionListener listener;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void executeLocalTransactionShouldCommitAndPersistRecord() {
        long now = System.currentTimeMillis();
        MessageDispatchTask task = task("MSG_TX_EXEC_1", "BIZ_TX_EXEC_1");
        task.setCreatedAtMillis(now);
        task.setExpireAtMillis(now + 60_000L);

        assertEquals(RocketMQLocalTransactionState.COMMIT,
                listener.executeLocalTransaction(messageWith(task), task));

        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_TX_EXEC_1");
        assertNotNull(record);
        assertEquals(MsgStatus.ACCEPTED, record.getStatus());
        assertEquals("SMS", record.getChannelType());
        assertEquals(1, record.getPriority());
        assertNotNull(record.getExpireTime());
    }

    @Test
    void executeLocalTransactionShouldReturnUnknownOnUncertainDbFailureAndRollbackOnDefiniteRejection() {
        MsgRecordMapper mockMapper = mock(MsgRecordMapper.class);
        TransactionTemplate mockTxTemplate = mock(TransactionTemplate.class);
        MsgRecordTransactionListener isolated = new MsgRecordTransactionListener(
                mockMapper, objectMapper, mockTxTemplate, new StatusReaperProperties());
        MessageDispatchTask task = task("MSG_TX_ERR", "BIZ_TX_ERR");

        // 1. 重复键冲突 → 明确 ROLLBACK
        doThrow(new DuplicateKeyException("uk_biz_id")).when(mockTxTemplate).executeWithoutResult(any());
        assertEquals(RocketMQLocalTransactionState.ROLLBACK,
                isolated.executeLocalTransaction(messageWith(task), task));

        // 2. 数据完整性错误 → 明确 ROLLBACK
        doThrow(new DataIntegrityViolationException("column too long")).when(mockTxTemplate).executeWithoutResult(any());
        assertEquals(RocketMQLocalTransactionState.ROLLBACK,
                isolated.executeLocalTransaction(messageWith(task), task));

        // 3. 提交瞬间断连/超时等不确定 DB 异常 → 返回 UNKNOWN 交由回查裁决，防止 DB 已提交却误删半消息
        doThrow(new DataAccessResourceFailureException("connection reset during commit"))
                .when(mockTxTemplate).executeWithoutResult(any());
        assertEquals(RocketMQLocalTransactionState.UNKNOWN,
                isolated.executeLocalTransaction(messageWith(task), task));
    }

    @Test
    void checkLocalTransactionShouldReturnUnknownWithinGraceWindowAndRollbackAfter() {
        MessageDispatchTask recentTask = task("MSG_TX_GRACE_RECENT", "BIZ_TX_GRACE_RECENT");
        recentTask.setCreatedAtMillis(System.currentTimeMillis() - 5_000L);
        assertEquals(RocketMQLocalTransactionState.UNKNOWN,
                listener.checkLocalTransaction(messageWith(recentTask)),
                "慢提交尚在 30s 宽限窗口内时不得提前一票否决 ROLLBACK");

        MessageDispatchTask oldTask = task("MSG_TX_GRACE_OLD", "BIZ_TX_GRACE_OLD");
        oldTask.setCreatedAtMillis(System.currentTimeMillis() - 60_000L);
        assertEquals(RocketMQLocalTransactionState.ROLLBACK,
                listener.checkLocalTransaction(messageWith(oldTask)),
                "超出 30s 宽限窗口仍无流水则回滚半消息");
    }

    @Test
    void checkLocalTransactionShouldCommitWhenRecordPersisted() {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_TX_CHECK_1")
                .bizId("BIZ_TX_CHECK_1")
                .templateCode("SMS_LOGIN_OTP")
                .receiver("13800138000")
                .renderedContent("您的登录验证码是 112233，5分钟内有效。")
                .status(MsgStatus.ACCEPTED)
                .build());

        assertEquals(RocketMQLocalTransactionState.COMMIT,
                listener.checkLocalTransaction(messageWith(task("MSG_TX_CHECK_1", "BIZ_TX_CHECK_1"))));
    }

    @Test
    void checkLocalTransactionShouldRollbackWhenRecordAbsent() {
        assertNull(msgRecordMapper.selectByMessageId("MSG_TX_CHECK_ABSENT"));

        assertEquals(RocketMQLocalTransactionState.ROLLBACK,
                listener.checkLocalTransaction(messageWith(task("MSG_TX_CHECK_ABSENT", "BIZ_TX_CHECK_ABSENT"))));
    }

    private MessageDispatchTask task(String messageId, String bizId) {
        return MessageDispatchTask.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("您的登录验证码是 112233，5分钟内有效。")
                .build();
    }

    private Message<byte[]> messageWith(MessageDispatchTask task) {
        try {
            return MessageBuilder.withPayload(objectMapper.writeValueAsBytes(task)).build();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
