package com.notifyhub.core.mq;

import com.notifyhub.core.channel.ChannelRouter;
import com.notifyhub.core.channel.ChannelSendResult;
import com.notifyhub.core.channel.ChannelSender;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MessageDispatchExecutorTest {

    private ChannelRouter channelRouter;
    private MsgRecordMapper msgRecordMapper;
    private MessageDispatchExecutor dispatchExecutor;

    @BeforeEach
    void setUp() {
        channelRouter = mock(ChannelRouter.class);
        msgRecordMapper = mock(MsgRecordMapper.class);
        when(msgRecordMapper.selectByMessageId("MSG_1")).thenReturn(MsgRecord.builder().id(100L).build());
        dispatchExecutor = new MessageDispatchExecutor(channelRouter, msgRecordMapper);
    }

    private MessageDispatchTask task(String messageId) {
        return MessageDispatchTask.builder()
                .messageId(messageId)
                .channelType("SMS")
                .receiver("13800138000")
                .renderedContent("文案")
                .build();
    }

    @Test
    void shouldMarkVendorAcceptedOnSuccess() {
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenReturn(ChannelSendResult.of("VENDOR_A", "VA_1"));

        dispatchExecutor.sendAndUpdate(task("MSG_1"));

        verify(msgRecordMapper).updateById(ArgumentMatchers.<MsgRecord>any());
    }

    @Test
    void shouldPropagateFailureForRetryWithoutMarkingFailed() {
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenThrow(new BizException(ErrorCode.VENDOR_CALL_FAILED, "VENDOR_A返回异常状态: 500"));

        assertThrows(BizException.class, () -> dispatchExecutor.sendAndUpdate(task("MSG_1")));

        verify(msgRecordMapper, never()).updateById(ArgumentMatchers.<MsgRecord>any());
    }

    @Test
    void shouldMarkFailedExplicitlyWhenRetriesExhausted() {
        dispatchExecutor.markFailed("MSG_1", "VENDOR_A返回异常状态: 500");

        verify(msgRecordMapper).updateById(ArgumentMatchers.<MsgRecord>any());
    }

    @Test
    void shouldSwallowExceptionWhenRecordMissing() {
        dispatchExecutor.markFailed("MSG_MISSING", "reason");

        verify(msgRecordMapper, never()).updateById(ArgumentMatchers.<MsgRecord>any());
    }

    @Test
    void shouldUseStatusConstants() {
        assertEquals(20, MsgStatus.VENDOR_ACCEPTED);
        assertEquals(40, MsgStatus.FAILED);
    }
}
