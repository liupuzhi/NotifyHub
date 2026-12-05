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
class UnknownStatusReaperTest {

    @Autowired
    private UnknownStatusReaper reaper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Test
    void shouldReapExpiredUnknownStatusToFailed() {
        insert("MSG_REAP_OLD", "BIZ_REAP_OLD", MsgStatus.UNKNOWN);
        // update_time 由数据库维护，直接回拨 10 分钟模拟长期未收到回执
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, "MSG_REAP_OLD")
                .set(MsgRecord::getUpdateTime, LocalDateTime.now().minusMinutes(10)));

        int reaped = reaper.reap();

        assertEquals(1, reaped);
        MsgRecord record = msgRecordMapper.selectByMessageId("MSG_REAP_OLD");
        assertNotNull(record);
        assertEquals(MsgStatus.FAILED, record.getStatus());
        assertEquals("超时未收到供应商回执，结果无法确认", record.getFailReason());
    }

    @Test
    void shouldKeepFreshUnknownStatusAndSkipOtherStatuses() {
        insert("MSG_REAP_FRESH", "BIZ_REAP_FRESH", MsgStatus.UNKNOWN);
        insert("MSG_REAP_DELIVERED", "BIZ_REAP_DELIVERED", MsgStatus.DELIVERED);

        int reaped = reaper.reap();

        assertEquals(0, reaped);
        assertEquals(MsgStatus.UNKNOWN, msgRecordMapper.selectByMessageId("MSG_REAP_FRESH").getStatus());
        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId("MSG_REAP_DELIVERED").getStatus());
    }

    private void insert(String messageId, String bizId, int status) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId(bizId)
                .templateCode("SMS_LOGIN_OTP")
                .receiver("13800138000")
                .renderedContent("您的登录验证码是 123456，5分钟内有效。")
                .status(status)
                .build());
    }
}
