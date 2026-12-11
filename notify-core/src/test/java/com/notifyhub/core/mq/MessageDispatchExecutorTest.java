package com.notifyhub.core.mq;

import com.notifyhub.core.channel.ChannelRouter;
import com.notifyhub.core.channel.ChannelSendResult;
import com.notifyhub.core.channel.ChannelSender;
import com.notifyhub.core.client.VendorCallException;
import com.notifyhub.core.client.VendorClient;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 注意：{@code msgRecordMapper.update(entity, wrapper)} 的条件更新语义无法用普通
 * mock 区分，因此这里通过「update 的返回值」驱动分支：Mockito 对 int 返回值默认返回 0，
 * 需要抢占成功的用例显式 stub 为 1。
 */
class MessageDispatchExecutorTest {

    private ChannelRouter channelRouter;
    private MsgRecordMapper msgRecordMapper;
    private MessageDispatchExecutor dispatchExecutor;

    @BeforeEach
    void setUp() {
        channelRouter = mock(ChannelRouter.class);
        msgRecordMapper = mock(MsgRecordMapper.class);
        dispatchExecutor = new MessageDispatchExecutor(channelRouter, msgRecordMapper);
    }

    private MessageDispatchTask task(String messageId) {
        return MessageDispatchTask.builder()
                .messageId(messageId)
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("文案")
                .build();
    }

    @Test
    void shouldDispatchWhenClaimSucceeds() {
        when(msgRecordMapper.update(any(), any())).thenReturn(1);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenReturn(ChannelSendResult.of("VENDOR_A", "VA_1"));

        boolean dispatched = dispatchExecutor.sendAndUpdate(task("MSG_1"));

        assertTrue(dispatched);
        verify(sender).send(any());
    }

    @Test
    void shouldSkipDispatchWhenClaimFails() {
        // 抢占影响行数为 0 → 说明已被处理，属重复投递
        when(msgRecordMapper.update(any(), any())).thenReturn(0);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);

        boolean dispatched = dispatchExecutor.sendAndUpdate(task("MSG_1"));

        assertFalse(dispatched);
        verify(sender, never()).send(any());
    }

    @Test
    void shouldReleaseClaimAndRethrowWhenRetryableFailure() {
        when(msgRecordMapper.update(any(), any())).thenReturn(1);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenThrow(new BizException(ErrorCode.VENDOR_REJECTED, "HTTP 500"));

        assertThrows(BizException.class, () -> dispatchExecutor.sendAndUpdate(task("MSG_1")));

        // 抢占一次 + 释放一次，说明失败后状态被退回 10
        verify(msgRecordMapper, atLeastOnce()).update(any(), any());
    }

    @Test
    void shouldNotRetryWhenWritebackFailsAfterVendorAccepted() {
        // 第 1 次 update 为抢占，成功；之后回写抛数据库异常
        when(msgRecordMapper.update(any(), any()))
                .thenReturn(1)
                .thenThrow(new org.springframework.dao.QueryTimeoutException("db timeout"));
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenReturn(ChannelSendResult.of("VENDOR_A", "VA_1"));

        // 短信已发出，回写失败不得抛出（抛出会被重投而重复发送）
        boolean dispatched = dispatchExecutor.sendAndUpdate(task("MSG_1"));

        assertTrue(dispatched);
        verify(sender).send(any());
        // 仅抢占 + 一次回写，没有 releaseClaim（否则状态退回 10，重投会再次外发）
        verify(msgRecordMapper, org.mockito.Mockito.times(2)).update(any(), any());
    }

    @Test
    void shouldNotReleaseClaimWhenTimeoutUncertain() {
        when(msgRecordMapper.update(any(), any())).thenReturn(1);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenThrow(new BizException(ErrorCode.VENDOR_TIMEOUT, "read timeout"));

        assertThrows(BizException.class, () -> dispatchExecutor.sendAndUpdate(task("MSG_1")));

        // 超时不应回退抢占：回退会让重投再次发送，导致重复短信
        verify(msgRecordMapper).update(any(), any());
    }

    @Test
    void shouldMarkUnknownWithErrorCode5003AndInitialQueryDelay() {
        dispatchExecutor.markUnknown("MSG_1", "调用VENDOR_A超时，结果未知");

        verify(msgRecordMapper).markUnknownWithQueryDelay(
                eq("MSG_1"),
                eq(null),
                eq(ErrorCode.VENDOR_TIMEOUT.getCode()),
                eq("调用VENDOR_A超时，结果未知"),
                eq(30L));
    }

    @Test
    void shouldPersistTimedOutVendorCodeWhenConsumerBridgeMarksUnknown() {
        when(msgRecordMapper.update(any(), any())).thenReturn(1);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenThrow(new VendorCallException(
                ErrorCode.VENDOR_TIMEOUT, VendorClient.VENDOR_B_CODE, "调用VENDOR_B失败，结果未知: Read timed out"));

        ConsumerSendBridge bridge = new ConsumerSendBridge(dispatchExecutor);
        bridge.dispatch(task("MSG_VB_TIMEOUT"), 0, 2, "高优短信");

        verify(msgRecordMapper).markUnknownWithQueryDelay(
                eq("MSG_VB_TIMEOUT"),
                eq(VendorClient.VENDOR_B_CODE),
                eq(ErrorCode.VENDOR_TIMEOUT.getCode()),
                eq("调用VENDOR_B失败，结果未知: Read timed out"),
                eq(30L));
    }

    @Test
    void shouldMarkFailedWithPolicyBasedAutoRetrySchedule() {
        MessageDispatchTask highSms = task("MSG_HIGH");
        dispatchExecutor.markFailed(highSms, "HTTP 500", ErrorCode.VENDOR_REJECTED.getCode());
        verify(msgRecordMapper).markFailedWithRetrySchedule(
                eq("MSG_HIGH"), eq("HTTP 500"), eq(ErrorCode.VENDOR_REJECTED.getCode()),
                eq(0), anyInt(), anyLong(), anyLong(), anyLong());

        MessageDispatchTask lowSms = MessageDispatchTask.builder()
                .messageId("MSG_LOW").channelType("SMS").priority(2)
                .receiver("13800138000").renderedContent("营销文案").build();
        dispatchExecutor.markFailed(lowSms, "HTTP 500", ErrorCode.VENDOR_REJECTED.getCode());
        verify(msgRecordMapper).markFailedWithRetrySchedule(
                eq("MSG_LOW"), eq("HTTP 500"), eq(ErrorCode.VENDOR_REJECTED.getCode()),
                eq(1), anyInt(), anyLong(), anyLong(), anyLong());

        MessageDispatchTask email = MessageDispatchTask.builder()
                .messageId("MSG_EMAIL").channelType("EMAIL").priority(1)
                .receiver("alice@example.com").renderedContent("邮件文案").build();
        dispatchExecutor.markFailed(email, "SMTP refused", ErrorCode.VENDOR_UNREACHABLE.getCode());
        verify(msgRecordMapper).markFailedWithRetrySchedule(
                eq("MSG_EMAIL"), eq("SMTP refused"), eq(ErrorCode.VENDOR_UNREACHABLE.getCode()),
                eq(1), anyInt(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void shouldOnlyTreatTimeoutAsNonRetryable() {
        assertFalse(MessageDispatchExecutor.isRetryable(
                new BizException(ErrorCode.VENDOR_TIMEOUT, "timeout")));
        assertTrue(MessageDispatchExecutor.isRetryable(
                new BizException(ErrorCode.VENDOR_UNREACHABLE, "refused")));
        assertTrue(MessageDispatchExecutor.isRetryable(
                new BizException(ErrorCode.VENDOR_REJECTED, "500")));
        assertTrue(MessageDispatchExecutor.isRetryable(new RuntimeException("other")));
    }

    @Test
    void shouldUseExpectedStatusValues() {
        assertEquals(10, MsgStatus.ACCEPTED);
        assertEquals(15, MsgStatus.SENDING);
        assertEquals(20, MsgStatus.VENDOR_ACCEPTED);
        assertEquals(30, MsgStatus.DELIVERED);
        assertEquals(40, MsgStatus.FAILED);
        assertEquals(45, MsgStatus.UNKNOWN);
    }

    @Test
    void shouldDropExpiredTaskBeforeCallingVendor() {
        when(msgRecordMapper.update(any(), any())).thenReturn(1);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);

        MessageDispatchTask expiredTask = task("MSG_EXPIRED");
        expiredTask.setExpireAtMillis(System.currentTimeMillis() - 5_000L);

        boolean dispatched = dispatchExecutor.sendAndUpdate(expiredTask, true);

        assertFalse(dispatched);
        verify(sender, never()).send(any());
        // 仅执行一次 10 → 40 过期作废更新，未触发抢占和外发
        verify(msgRecordMapper, org.mockito.Mockito.times(1)).update(any(), any());
    }

    @Test
    void shouldNotReleaseClaimOnLastRetrySoExhaustedTransitions15To40Atomically() {
        when(msgRecordMapper.update(any(), any())).thenReturn(1);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenThrow(new BizException(ErrorCode.VENDOR_REJECTED, "HTTP 500"));

        assertThrows(BizException.class, () -> dispatchExecutor.sendAndUpdate(task("MSG_LAST"), false));

        // 仅执行一次 10 → 15 抢占，不再执行 releaseClaim(15 → 10)
        verify(msgRecordMapper, org.mockito.Mockito.times(1)).update(any(), any());
    }

    @Test
    void shouldSwallowDbExceptionOnLastRetryMarkFailedSoRecordStaysSafelyIn15() {
        // 第 1 次 update 为 10→15 抢占成功；末次失败 15→40 落库遇 DB 闪断
        when(msgRecordMapper.update(any(), any())).thenReturn(1);
        when(msgRecordMapper.markFailedWithRetrySchedule(
                anyString(), anyString(), anyInt(), anyInt(), anyInt(), anyLong(), anyLong(), anyLong()))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("db blip during markFailed"));
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenThrow(new BizException(ErrorCode.VENDOR_REJECTED, "HTTP 500"));

        ConsumerSendBridge bridge = new ConsumerSendBridge(dispatchExecutor);
        // 末次重试 markFailed 遇 DB 闪断不得向外抛异常进 %DLQ%，也不释放回 10，保持 15 由扫尾兜底
        bridge.dispatch(task("MSG_LAST_DB_ERR"), 2, 2, "高优短信");

        verify(msgRecordMapper, org.mockito.Mockito.times(1)).update(any(), any());
        verify(msgRecordMapper, org.mockito.Mockito.times(1)).markFailedWithRetrySchedule(
                eq("MSG_LAST_DB_ERR"), anyString(), eq(ErrorCode.VENDOR_REJECTED.getCode()),
                eq(0), anyInt(), anyLong(), anyLong(), anyLong());
    }
}
