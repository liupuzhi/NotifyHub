package com.notifyhub.core.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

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
        MessageDispatchTask task = task("MSG_TX_EXEC_1", "BIZ_TX_EXEC_1");

        assertEquals(RocketMQLocalTransactionState.COMMIT,
                listener.executeLocalTransaction(messageWith(task), task));

        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_TX_EXEC_1");
        assertNotNull(record);
        assertEquals(MsgStatus.ACCEPTED, record.getStatus());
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
