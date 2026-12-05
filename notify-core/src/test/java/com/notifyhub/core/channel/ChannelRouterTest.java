package com.notifyhub.core.channel;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.mq.MessageDispatchTask;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChannelRouterTest {

    @Test
    void shouldRouteByChannelType() {
        ChannelSender sms = stubSender("SMS", "VENDOR_A");
        ChannelSender email = stubSender("EMAIL", "EMAIL_MOCK");
        ChannelRouter router = new ChannelRouter(List.of(sms, email));

        assertEquals("VENDOR_A", router.route("SMS").send(new MessageDispatchTask()).vendorCode());
        assertEquals("EMAIL_MOCK", router.route("EMAIL").send(new MessageDispatchTask()).vendorCode());
    }

    @Test
    void shouldFailWhenChannelNotRegistered() {
        ChannelRouter router = new ChannelRouter(List.of(stubSender("SMS", "VENDOR_A")));

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> router.route("WECHAT"));
        assertEquals("未找到渠道发送策略: WECHAT", ex.getMessage());
    }

    @Test
    void shouldRejectDuplicateChannelRegistration() {
        ChannelSender first = stubSender("SMS", "VENDOR_A");
        ChannelSender duplicate = stubSender("SMS", "VENDOR_B");

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new ChannelRouter(List.of(first, duplicate)));
        assertEquals("渠道发送策略重复注册: SMS", ex.getMessage());
    }

    private ChannelSender stubSender(String channelType, String vendorCode) {
        return new ChannelSender() {
            @Override
            public String channelType() {
                return channelType;
            }

            @Override
            public ChannelSendResult send(MessageDispatchTask task) {
                return ChannelSendResult.of(vendorCode, "VM_1");
            }
        };
    }

    @Test
    void shouldPropagateSenderFailure() {
        ChannelSender broken = new ChannelSender() {
            @Override
            public String channelType() {
                return "SMS";
            }

            @Override
            public ChannelSendResult send(MessageDispatchTask task) {
                throw new BizException(ErrorCode.VENDOR_CALL_FAILED, "VENDOR_A返回异常状态: 500");
            }
        };
        ChannelRouter router = new ChannelRouter(List.of(broken));

        BizException ex = assertThrows(BizException.class,
                () -> router.route("SMS").send(new MessageDispatchTask()));
        assertEquals(ErrorCode.VENDOR_CALL_FAILED.getCode(), ex.getCode());
    }
}
