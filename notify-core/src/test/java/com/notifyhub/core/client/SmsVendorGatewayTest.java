package com.notifyhub.core.client;

import com.notifyhub.core.channel.ChannelSendResult;
import com.notifyhub.core.channel.SmsChannelSender;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.mq.MessageDispatchTask;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SmsVendorGateway} 与 {@link SmsChannelSender} 单元测试：验证主通道优先、熔断/可重试失败切流及超时防双发策略。
 */
class SmsVendorGatewayTest {

    private VendorClient vendorClient;
    private SmsVendorGateway gateway;

    @BeforeEach
    void setUp() {
        vendorClient = mock(VendorClient.class);
        gateway = new SmsVendorGateway(vendorClient);
    }

    @Test
    void shouldSendViaPrimaryVendorAWhenHealthy() {
        when(vendorClient.sendViaVendorA("MSG_1", "13800138000", "验证码 123456")).thenReturn("VA_100");

        ChannelSendResult result = gateway.send("MSG_1", "13800138000", "验证码 123456");

        assertEquals(VendorClient.VENDOR_A_CODE, result.vendorCode());
        assertEquals("VA_100", result.vendorMsgId());
        verify(vendorClient, never()).sendViaVendorB("MSG_1", "13800138000", "验证码 123456");
    }

    @Test
    void shouldFallbackToVendorBWhenCircuitBreakerRejectsCall() {
        when(vendorClient.sendViaVendorB("MSG_2", "13800138000", "验证码 123456")).thenReturn("VB_200");
        CircuitBreaker cb = CircuitBreaker.ofDefaults(SmsVendorGateway.VENDOR_A_CIRCUIT_BREAKER);
        cb.transitionToOpenState();
        CallNotPermittedException openEx = CallNotPermittedException.createCallNotPermittedException(cb);

        ChannelSendResult result = gateway.fallbackToVendorB("MSG_2", "13800138000", "验证码 123456", openEx);

        assertEquals(VendorClient.VENDOR_B_CODE, result.vendorCode());
        assertEquals("VB_200", result.vendorMsgId());
        verify(vendorClient).sendViaVendorB("MSG_2", "13800138000", "验证码 123456");
    }

    @Test
    void shouldFallbackToVendorBWhenVendorARejectsOrIsUnreachable() {
        when(vendorClient.sendViaVendorB("MSG_3", "13800138000", "文案")).thenReturn("VB_300");
        VendorCallException rejected = new VendorCallException(
                ErrorCode.VENDOR_REJECTED, VendorClient.VENDOR_A_CODE, "VENDOR_A返回异常状态: 500");

        ChannelSendResult result1 = gateway.fallbackToVendorB("MSG_3", "13800138000", "文案", rejected);
        assertEquals(VendorClient.VENDOR_B_CODE, result1.vendorCode());
        assertEquals("VB_300", result1.vendorMsgId());

        when(vendorClient.sendViaVendorB("MSG_4", "13800138000", "文案")).thenReturn("VB_400");
        VendorCallException unreachable = new VendorCallException(
                ErrorCode.VENDOR_UNREACHABLE, VendorClient.VENDOR_A_CODE, "Connection refused");

        ChannelSendResult result2 = gateway.fallbackToVendorB("MSG_4", "13800138000", "文案", unreachable);
        assertEquals(VendorClient.VENDOR_B_CODE, result2.vendorCode());
        assertEquals("VB_400", result2.vendorMsgId());
    }

    @Test
    void shouldNotFallbackToVendorBWhenVendorATimesOutToAvoidDuplicateSms() {
        VendorCallException timeout = new VendorCallException(
                ErrorCode.VENDOR_TIMEOUT, VendorClient.VENDOR_A_CODE, "Read timed out");

        VendorCallException thrown = assertThrows(VendorCallException.class,
                () -> gateway.fallbackToVendorB("MSG_5", "13800138000", "验证码 999999", timeout));

        assertSame(timeout, thrown);
        verify(vendorClient, never()).sendViaVendorB("MSG_5", "13800138000", "验证码 999999");
    }

    @Test
    void shouldPropagateVendorBFailureWhenBothVendorsFail() {
        VendorCallException primaryFail = new VendorCallException(
                ErrorCode.VENDOR_REJECTED, VendorClient.VENDOR_A_CODE, "VENDOR_A 500");
        VendorCallException backupFail = new VendorCallException(
                ErrorCode.VENDOR_UNREACHABLE, VendorClient.VENDOR_B_CODE, "VENDOR_B refused");
        when(vendorClient.sendViaVendorB("MSG_6", "13800138000", "文案")).thenThrow(backupFail);

        VendorCallException thrown = assertThrows(VendorCallException.class,
                () -> gateway.fallbackToVendorB("MSG_6", "13800138000", "文案", primaryFail));

        assertSame(backupFail, thrown);
        assertEquals(VendorClient.VENDOR_B_CODE, thrown.getVendorCode());
    }

    @Test
    void shouldReturnActualEffectiveVendorCodeThroughSmsChannelSender() {
        SmsVendorGateway mockGateway = mock(SmsVendorGateway.class);
        when(mockGateway.send("MSG_7", "13800138000", "切流文案"))
                .thenReturn(ChannelSendResult.of(VendorClient.VENDOR_B_CODE, "VB_700"));
        SmsChannelSender sender = new SmsChannelSender(mockGateway);

        MessageDispatchTask task = MessageDispatchTask.builder()
                .messageId("MSG_7")
                .channelType("SMS")
                .receiver("13800138000")
                .renderedContent("切流文案")
                .build();

        ChannelSendResult result = sender.send(task);
        assertEquals(VendorClient.VENDOR_B_CODE, result.vendorCode());
        assertEquals("VB_700", result.vendorMsgId());
    }
}
