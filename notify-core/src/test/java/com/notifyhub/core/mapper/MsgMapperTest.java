package com.notifyhub.core.mapper;

import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.model.entity.MsgTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MsgMapperTest {

    @Autowired
    private MsgTemplateMapper msgTemplateMapper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Test
    void shouldQuerySeedTemplateAndInsertNewTemplate() {
        MsgTemplate seed = msgTemplateMapper.selectByTemplateCode("SMS_LOGIN_OTP");
        assertNotNull(seed);
        assertEquals("SMS", seed.getChannelType());
        assertEquals(1, seed.getPriority());
        assertEquals(1, seed.getStatus());

        MsgTemplate custom = MsgTemplate.builder()
                .templateCode("SMS_MARKETING_PROMO_TEST")
                .channelType("SMS")
                .priority(2)
                .content("限时活动开启，点击查看 ${url}")
                .status(1)
                .build();
        assertEquals(1, msgTemplateMapper.insert(custom));
        assertNotNull(custom.getId());

        MsgTemplate loaded = msgTemplateMapper.selectByTemplateCode("SMS_MARKETING_PROMO_TEST");
        assertNotNull(loaded);
        assertEquals(2, loaded.getPriority());
        assertNotNull(loaded.getCreateTime());
    }

    @Test
    void shouldInsertUpdateAndQueryMsgRecord() {
        MsgRecord record = MsgRecord.builder()
                .messageId("msg_test_001")
                .bizId("biz_test_001")
                .templateCode("SMS_LOGIN_OTP")
                .receiver("13800138000")
                .renderedContent("您的登录验证码是 123456，5分钟内有效。")
                .status(10)
                .build();
        assertEquals(1, msgRecordMapper.insert(record));
        assertNotNull(record.getId());

        record.setVendorCode("VENDOR_A");
        record.setVendorMsgId("VA_9981");
        record.setStatus(20);
        assertEquals(1, msgRecordMapper.updateById(record));

        MsgRecord byMsgId = msgRecordMapper.selectByMessageId("msg_test_001");
        MsgRecord byBizId = msgRecordMapper.selectByBizId("biz_test_001");
        MsgRecord byVendorMsgId = msgRecordMapper.selectByVendorMsgId("VA_9981");

        assertNotNull(byMsgId);
        assertNotNull(byBizId);
        assertNotNull(byVendorMsgId);
        assertEquals(20, byMsgId.getStatus());
        assertEquals("VENDOR_A", byBizId.getVendorCode());
        assertEquals("msg_test_001", byVendorMsgId.getMessageId());
    }
}
