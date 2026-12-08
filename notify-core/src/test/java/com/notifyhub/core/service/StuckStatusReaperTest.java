package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class StuckStatusReaperTest {

    @Autowired
    private StuckStatusReaper reaper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Test
    void shouldMarkStaleSendingAsUnknown() {
        insert("MSG_STUCK_15", "BIZ_STUCK_15", MsgStatus.SENDING);
        backdate("MSG_STUCK_15", 10);

        int marked = reaper.markStaleSendingAsUnknown();

        assertEquals(1, marked);
        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_STUCK_15");
        assertEquals(MsgStatus.UNKNOWN, record.getStatus());
        assertEquals("抢占发送权后未完成外发，结果未知，待人工核对", record.getFailReason());
        assertEquals(1, record.getManualReview());
    }

    @Test
    void shouldKeepFreshSendingUntouched() {
        insert("MSG_FRESH_15", "BIZ_FRESH_15", MsgStatus.SENDING);

        int marked = reaper.markStaleSendingAsUnknown();

        assertEquals(0, marked);
        assertEquals(MsgStatus.SENDING,
                msgRecordMapper.selectByMessageId("MSG_FRESH_15").getStatus());
    }

    @Test
    void shouldReapExpiredUnknownToFailed() {
        insert("MSG_STUCK_45", "BIZ_STUCK_45", MsgStatus.UNKNOWN);
        backdate("MSG_STUCK_45", 10);

        int reaped = reaper.reapExpiredUnknown();

        assertEquals(1, reaped);
        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_STUCK_45");
        assertEquals(MsgStatus.FAILED, record.getStatus());
        assertEquals("超时未收到供应商回执，结果无法确认", record.getFailReason());
    }

    @Test
    void shouldKeepManualReviewFlagWhenStaleSendingReapedToFailed() {
        insert("MSG_STUCK_LATE", "BIZ_STUCK_LATE", MsgStatus.SENDING);
        backdate("MSG_STUCK_LATE", 10);
        assertEquals(1, reaper.markStaleSendingAsUnknown());

        backdate("MSG_STUCK_LATE", 10);
        assertEquals(1, reaper.reapExpiredUnknown());

        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_STUCK_LATE");
        assertEquals(MsgStatus.FAILED, record.getStatus());
        assertEquals(1, record.getManualReview());
    }

    @Test
    void shouldNotTouchOtherStatuses() {
        insert("MSG_DONE_30", "BIZ_DONE_30", MsgStatus.DELIVERED);
        backdate("MSG_DONE_30", 10);

        assertEquals(0, reaper.markStaleSendingAsUnknown());
        assertEquals(0, reaper.reapExpiredUnknown());
        assertEquals(MsgStatus.DELIVERED,
                msgRecordMapper.selectByMessageId("MSG_DONE_30").getStatus());
    }

    private void insert(String messageId, String bizId, int status) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .receiver("13800138000")
                .renderedContent("验证码 123456")
                .status(status)
                .build());
    }

    private void backdate(String messageId, int minutes) {
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, messageId)
                .set(MsgRecord::getUpdateTime, LocalDateTime.now().minusMinutes(minutes)));
        assertNotNull(msgRecordMapper.selectByMessageId(messageId));
    }
}
