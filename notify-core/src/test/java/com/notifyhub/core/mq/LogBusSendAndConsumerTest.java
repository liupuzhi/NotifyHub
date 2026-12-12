package com.notifyhub.core.mq;

import com.notifyhub.core.batch.TaskCancelChecker;
import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.handler.MqDispatchHandler;
import com.notifyhub.core.channel.ChannelRouter;
import com.notifyhub.core.channel.ChannelSendResult;
import com.notifyhub.core.channel.ChannelSender;
import com.notifyhub.core.client.VendorCallException;
import com.notifyhub.core.client.VendorClient;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.LogBusProperties;
import com.notifyhub.core.config.StatusReaperProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.dto.MessageSendReq;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.service.CompensationPolicy;
import com.notifyhub.core.service.TemplateCacheService;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.Message;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * V5 日志总线模式（{@code notify.log-bus.enabled=true}）全路径单元测试：
 * 验证入口入队、单条消费外发、群发分片消费与补偿重投零同步写库，并正确投递 {@link MsgLogEvent}。
 */
class LogBusSendAndConsumerTest {

    private LogBusProperties logBusProperties;
    private StatusReaperProperties statusProperties;
    private MsgRecordMapper msgRecordMapper;
    private TransactionalMessageSender transactionalMessageSender;
    private MsgLogEventPublisher msgLogEventPublisher;
    private RocketMQTemplate rocketMQTemplate;
    private RedisDispatchClaimGuard dispatchClaimGuard;
    private ChannelRouter channelRouter;

    @BeforeEach
    void setUp() {
        logBusProperties = new LogBusProperties();
        logBusProperties.setEnabled(true);
        statusProperties = new StatusReaperProperties();
        msgRecordMapper = mock(MsgRecordMapper.class);
        transactionalMessageSender = mock(TransactionalMessageSender.class);
        msgLogEventPublisher = mock(MsgLogEventPublisher.class);
        rocketMQTemplate = mock(RocketMQTemplate.class);
        dispatchClaimGuard = mock(RedisDispatchClaimGuard.class);
        channelRouter = mock(ChannelRouter.class);
    }

    private SendResult sendOk() {
        SendResult result = new SendResult();
        result.setSendStatus(SendStatus.SEND_OK);
        return result;
    }

    private SendContext sampleSendContext() {
        MessageSendReq req = new MessageSendReq();
        req.setBizId("BIZ_V5_1");
        req.setTemplateCode("SMS_LOGIN_OTP");
        req.setReceiver("13800138000");

        SendContext ctx = new SendContext(req);
        ctx.setBizId("BIZ_V5_1");
        ctx.setTemplateCode("SMS_LOGIN_OTP");
        ctx.setTemplate(MsgTemplate.builder()
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .build());
        ctx.setReceiver("13800138000");
        ctx.setRenderedContent("您的登录验证码是 123456");
        return ctx;
    }

    private MessageDispatchTask smsTask(String messageId, int priority) {
        return MessageDispatchTask.builder()
                .messageId(messageId)
                .bizId("BIZ_" + messageId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(priority)
                .receiver("13800138000")
                .renderedContent("验证码 123456")
                .build();
    }

    @Test
    void mqDispatchHandlerShouldDispatchTaskAndPublishAcceptedEventWithoutSyncDbWrite() {
        when(rocketMQTemplate.syncSend(eq(MqTopics.SMS_HIGH), any(Message.class), anyLong()))
                .thenReturn(sendOk());
        when(msgLogEventPublisher.publishQuietly(any(MsgLogEvent.class))).thenReturn(true);

        MqDispatchHandler handler = new MqDispatchHandler(
                transactionalMessageSender, statusProperties, logBusProperties, msgLogEventPublisher, rocketMQTemplate);

        SendContext ctx = sampleSendContext();
        handler.handle(ctx);

        assertNotNull(ctx.getMessageId());
        verifyNoInteractions(transactionalMessageSender);
        verify(rocketMQTemplate).syncSend(eq(MqTopics.SMS_HIGH), any(Message.class), anyLong());

        ArgumentCaptor<MsgLogEvent> eventCaptor = ArgumentCaptor.forClass(MsgLogEvent.class);
        verify(msgLogEventPublisher).publishQuietly(eventCaptor.capture());
        MsgLogEvent accepted = eventCaptor.getValue();
        assertTrue(accepted.isCreateEvent());
        assertEquals(ctx.getMessageId(), accepted.getMessageId());
        assertEquals("BIZ_V5_1", accepted.getBizId());
        assertEquals(MsgStatus.ACCEPTED, accepted.getStatus());
        assertEquals("SMS", accepted.getChannelType());
        assertEquals(1, accepted.getPriority());
        assertNotNull(accepted.getExpireAtMillis());
    }

    @Test
    void mqDispatchHandlerShouldThrowBeforePublishingLogEventWhenBusinessTopicSendFails() {
        when(rocketMQTemplate.syncSend(eq(MqTopics.SMS_HIGH), any(Message.class), anyLong()))
                .thenThrow(new RuntimeException("broker timeout"));

        MqDispatchHandler handler = new MqDispatchHandler(
                transactionalMessageSender, statusProperties, logBusProperties, msgLogEventPublisher, rocketMQTemplate);

        BizException ex = assertThrows(BizException.class, () -> handler.handle(sampleSendContext()));
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), ex.getCode());
        verifyNoInteractions(msgLogEventPublisher);
    }

    @Test
    void mqDispatchHandlerShouldRetryAcceptedLogEventOnceWithoutThrowingAfterBusinessQueued() {
        when(rocketMQTemplate.syncSend(eq(MqTopics.SMS_HIGH), any(Message.class), anyLong()))
                .thenReturn(sendOk());
        when(msgLogEventPublisher.publishQuietly(any(MsgLogEvent.class)))
                .thenReturn(false)
                .thenReturn(true);

        MqDispatchHandler handler = new MqDispatchHandler(
                transactionalMessageSender, statusProperties, logBusProperties, msgLogEventPublisher, rocketMQTemplate);

        SendContext ctx = sampleSendContext();
        handler.handle(ctx);

        assertNotNull(ctx.getMessageId());
        verify(msgLogEventPublisher, times(2)).publishQuietly(any(MsgLogEvent.class));
    }

    @Test
    void dispatchExecutorShouldUseRedisClaimAndEmitStatus20WithOptionalOutOfOrderDelay() {
        logBusProperties.setVendorAcceptedEventDelayMs(25L);
        when(dispatchClaimGuard.tryClaim("MSG_SMS_1")).thenReturn(true);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);
        when(sender.send(any())).thenReturn(ChannelSendResult.of("VENDOR_A", "VA_1"));

        MessageDispatchExecutor executor = new MessageDispatchExecutor(
                channelRouter, msgRecordMapper, statusProperties,
                logBusProperties, dispatchClaimGuard, msgLogEventPublisher);

        long startNs = System.nanoTime();
        assertTrue(executor.sendAndUpdate(smsTask("MSG_SMS_1", 1)));
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertTrue(elapsedMs >= 20L, "开启 20 上报乱序延迟 25ms 后耗时应不少于 20ms，实际=" + elapsedMs);
        verifyNoInteractions(msgRecordMapper);
        verify(dispatchClaimGuard).tryClaim("MSG_SMS_1");
        verify(dispatchClaimGuard, never()).release(anyString());

        ArgumentCaptor<MsgLogEvent> captor = ArgumentCaptor.forClass(MsgLogEvent.class);
        verify(msgLogEventPublisher).publishQuietly(captor.capture());
        MsgLogEvent event = captor.getValue();
        assertEquals(MsgLogEvent.TYPE_TRANSITION, event.getEventType());
        assertEquals("MSG_SMS_1", event.getMessageId());
        assertEquals(MsgStatus.VENDOR_ACCEPTED, event.getStatus());
        assertEquals("VENDOR_A", event.getVendorCode());
        assertEquals("VA_1", event.getVendorMsgId());
    }

    @Test
    void dispatchExecutorShouldEmitStatus30DirectlyForEmailChannelWithoutDelay() {
        logBusProperties.setVendorAcceptedEventDelayMs(500L);
        when(dispatchClaimGuard.tryClaim("MSG_EMAIL_1")).thenReturn(true);
        ChannelSender emailSender = mock(ChannelSender.class);
        when(channelRouter.route("EMAIL")).thenReturn(emailSender);
        when(emailSender.send(any())).thenReturn(ChannelSendResult.delivered("EMAIL_MOCK", "EM_1"));

        MessageDispatchExecutor executor = new MessageDispatchExecutor(
                channelRouter, msgRecordMapper, statusProperties,
                logBusProperties, dispatchClaimGuard, msgLogEventPublisher);

        MessageDispatchTask emailTask = MessageDispatchTask.builder()
                .messageId("MSG_EMAIL_1").channelType("EMAIL").priority(2)
                .receiver("alice@example.com").renderedContent("欢迎").build();

        long startNs = System.nanoTime();
        assertTrue(executor.sendAndUpdate(emailTask));
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertTrue(elapsedMs < 200L, "邮件直达 30 不应受 20 乱序演练延迟影响");
        verifyNoInteractions(msgRecordMapper);

        ArgumentCaptor<MsgLogEvent> captor = ArgumentCaptor.forClass(MsgLogEvent.class);
        verify(msgLogEventPublisher).publishQuietly(captor.capture());
        assertEquals(MsgStatus.DELIVERED, captor.getValue().getStatus());
        assertEquals("EMAIL_MOCK", captor.getValue().getVendorCode());
        assertEquals("EM_1", captor.getValue().getVendorMsgId());
    }

    @Test
    void dispatchExecutorShouldSkipDuplicateWhenRedisClaimFails() {
        when(dispatchClaimGuard.tryClaim("MSG_DUP_1")).thenReturn(false);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);

        MessageDispatchExecutor executor = new MessageDispatchExecutor(
                channelRouter, msgRecordMapper, statusProperties,
                logBusProperties, dispatchClaimGuard, msgLogEventPublisher);

        assertFalse(executor.sendAndUpdate(smsTask("MSG_DUP_1", 1)));
        verify(sender, never()).send(any());
        verifyNoInteractions(msgRecordMapper, msgLogEventPublisher);
    }

    @Test
    void dispatchExecutorAndBridgeShouldHandleRetryReleaseExhausted40Timeout45AndExpired4012() {
        MessageDispatchExecutor executor = new MessageDispatchExecutor(
                channelRouter, msgRecordMapper, statusProperties,
                logBusProperties, dispatchClaimGuard, msgLogEventPublisher);
        ConsumerSendBridge bridge = new ConsumerSendBridge(executor);
        ChannelSender sender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(sender);

        // 1. 非末次可重试失败：释放 Redis 抢占锁并抛异常等待 RocketMQ 重投
        when(dispatchClaimGuard.tryClaim("MSG_RETRY_1")).thenReturn(true);
        when(sender.send(any())).thenThrow(new BizException(ErrorCode.VENDOR_REJECTED, "HTTP 500"));
        assertThrows(BizException.class, () -> bridge.dispatch(smsTask("MSG_RETRY_1", 2), 0, 2, "低优短信"));
        verify(dispatchClaimGuard).release("MSG_RETRY_1");
        verifyNoInteractions(msgLogEventPublisher);

        // 2. 末次重试耗尽（低优短信）：不释放锁，发 40 且 scheduleAutoRetry=true
        when(dispatchClaimGuard.tryClaim("MSG_EXHAUST_LOW")).thenReturn(true);
        bridge.dispatch(smsTask("MSG_EXHAUST_LOW", 2), 2, 2, "低优短信");
        verify(dispatchClaimGuard, never()).release("MSG_EXHAUST_LOW");

        // 3. 备通道读超时 5003：不释放锁，发 45 且保留 vendorCode=VENDOR_B
        when(dispatchClaimGuard.tryClaim("MSG_TIMEOUT_B")).thenReturn(true);
        org.mockito.Mockito.doThrow(new VendorCallException(
                ErrorCode.VENDOR_TIMEOUT, VendorClient.VENDOR_B_CODE, "read timeout"))
                .when(sender).send(any());
        bridge.dispatch(smsTask("MSG_TIMEOUT_B", 1), 0, 2, "高优短信");
        verify(dispatchClaimGuard, never()).release("MSG_TIMEOUT_B");

        // 4. 过期作废（首次抢占成功发 40/4012，重复投递抢占失败直接跳过）
        MessageDispatchTask expired = smsTask("MSG_EXPIRED_1", 1);
        expired.setExpireAtMillis(System.currentTimeMillis() - 5_000L);
        when(dispatchClaimGuard.tryClaim("MSG_EXPIRED_1")).thenReturn(true, false);
        assertFalse(executor.sendAndUpdate(expired));
        assertFalse(executor.sendAndUpdate(expired));

        ArgumentCaptor<MsgLogEvent> captor = ArgumentCaptor.forClass(MsgLogEvent.class);
        verify(msgLogEventPublisher, times(3)).publishQuietly(captor.capture());
        List<MsgLogEvent> events = captor.getAllValues();

        MsgLogEvent exhaustedEvent = events.get(0);
        assertEquals("MSG_EXHAUST_LOW", exhaustedEvent.getMessageId());
        assertEquals(MsgStatus.FAILED, exhaustedEvent.getStatus());
        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), exhaustedEvent.getErrorCode());
        assertEquals(Boolean.TRUE, exhaustedEvent.getScheduleAutoRetry());

        MsgLogEvent timeoutEvent = events.get(1);
        assertEquals("MSG_TIMEOUT_B", timeoutEvent.getMessageId());
        assertEquals(MsgStatus.UNKNOWN, timeoutEvent.getStatus());
        assertEquals(VendorClient.VENDOR_B_CODE, timeoutEvent.getVendorCode());
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), timeoutEvent.getErrorCode());
        assertEquals(30L, timeoutEvent.getInitialQueryDelaySeconds());

        MsgLogEvent expiredEvent = events.get(2);
        assertEquals("MSG_EXPIRED_1", expiredEvent.getMessageId());
        assertEquals(MsgStatus.FAILED, expiredEvent.getStatus());
        assertEquals(ErrorCode.MESSAGE_EXPIRED.getCode(), expiredEvent.getErrorCode());
        assertEquals(Boolean.FALSE, expiredEvent.getScheduleAutoRetry());

        verifyNoInteractions(msgRecordMapper);
    }

    @Test
    @SuppressWarnings("unchecked")
    void batchDispatchProcessorShouldEmitLogEventsAndSkipClaimedItemsOnCancelledRedelivery() {
        Set<String> claimed = new HashSet<>();
        when(dispatchClaimGuard.tryClaim(anyString())).thenAnswer(inv -> claimed.add(inv.getArgument(0)));
        when(dispatchClaimGuard.isClaimed(anyString())).thenAnswer(inv -> claimed.contains(inv.getArgument(0)));
        org.mockito.Mockito.doAnswer(inv -> {
            claimed.remove(inv.getArgument(0));
            return null;
        }).when(dispatchClaimGuard).release(anyString());

        TaskCancelChecker cancelChecker = mock(TaskCancelChecker.class);
        when(cancelChecker.isCancelled("TASK_V5")).thenReturn(false);

        ChannelSender smsSender = mock(ChannelSender.class);
        when(channelRouter.route("SMS")).thenReturn(smsSender);
        when(smsSender.send(any())).thenAnswer(inv -> {
            MessageDispatchTask t = inv.getArgument(0);
            if ("MSG_B_2".equals(t.getMessageId())) {
                throw new BizException(ErrorCode.VENDOR_REJECTED, "HTTP 500");
            }
            return ChannelSendResult.of("VENDOR_A", "VA_" + t.getMessageId());
        });

        MessageDispatchExecutor executor = new MessageDispatchExecutor(
                channelRouter, msgRecordMapper, statusProperties,
                logBusProperties, dispatchClaimGuard, msgLogEventPublisher);
        BatchDispatchProcessor processor = new BatchDispatchProcessor(
                cancelChecker, msgRecordMapper, new ConsumerSendBridge(executor),
                logBusProperties, dispatchClaimGuard, msgLogEventPublisher);

        BatchDispatchMessage batch = BatchDispatchMessage.builder()
                .taskId("TASK_V5")
                .batchNo(1)
                .templateCode("SMS_MARKETING")
                .channelType("SMS")
                .priority(2)
                .items(List.of(
                        BatchDispatchItem.builder().messageId("MSG_B_1").bizId("TASK_V5_1")
                                .receiver("13800138001").renderedContent("c1").build(),
                        BatchDispatchItem.builder().messageId("MSG_B_2").bizId("TASK_V5_2")
                                .receiver("13800138002").renderedContent("c2").build(),
                        BatchDispatchItem.builder().messageId("MSG_B_3").bizId("TASK_V5_3")
                                .receiver("13800138003").renderedContent("c3").build()))
                .build();

        // 第 1 次消费：MSG_B_1 成功(20，保留锁)，MSG_B_2 失败释放锁并上抛触发重投
        assertThrows(BizException.class, () -> processor.process(batch, 0, 2));
        assertTrue(claimed.contains("MSG_B_1"));
        assertFalse(claimed.contains("MSG_B_2"));

        // 重投前撤回任务：仅对未持锁的 MSG_B_2 与 MSG_B_3 批量发送 40 撤回事件，不覆盖已发出的 MSG_B_1
        when(cancelChecker.isCancelled("TASK_V5")).thenReturn(true);
        processor.process(batch, 1, 2);

        ArgumentCaptor<List<MsgLogEvent>> batchCaptor = ArgumentCaptor.forClass(List.class);
        verify(msgLogEventPublisher).publishBatch(batchCaptor.capture());
        List<MsgLogEvent> cancelledEvents = batchCaptor.getValue();
        assertEquals(List.of("MSG_B_2", "MSG_B_3"),
                cancelledEvents.stream().map(MsgLogEvent::getMessageId).toList());
        assertTrue(cancelledEvents.stream().allMatch(e ->
                e.isCreateEvent()
                        && Integer.valueOf(MsgStatus.FAILED).equals(e.getStatus())
                        && BatchDispatchProcessor.TASK_CANCELLED_REASON.equals(e.getFailReason())));
        verifyNoInteractions(msgRecordMapper);
    }

    @Test
    void compensationPolicyShouldReleaseRedisClaimBeforeRequeueingInLogBusMode() {
        TemplateCacheService templateCacheService = mock(TemplateCacheService.class);
        TaskCancelChecker taskCancelChecker = mock(TaskCancelChecker.class);
        when(msgRecordMapper.claimForRequeue(10L, MsgStatus.FAILED, 0)).thenReturn(1);
        when(rocketMQTemplate.syncSend(eq(MqTopics.SMS_LOW), any(MessageDispatchTask.class)))
                .thenReturn(sendOk());

        CompensationPolicy policy = new CompensationPolicy(
                msgRecordMapper, statusProperties, rocketMQTemplate,
                templateCacheService, taskCancelChecker, logBusProperties, dispatchClaimGuard);

        MsgRecord lowSms = MsgRecord.builder()
                .id(10L)
                .messageId("MSG_COMP_1")
                .bizId("BIZ_COMP_1")
                .templateCode("SMS_LOW")
                .channelType("SMS")
                .priority(2)
                .receiver("13800138000")
                .renderedContent("活动文案")
                .status(MsgStatus.FAILED)
                .errorCode(ErrorCode.VENDOR_REJECTED.getCode())
                .requeueCount(0)
                .expireTime(LocalDateTime.now().plusHours(1))
                .build();

        assertTrue(policy.requeueOrTerminate(lowSms, MsgStatus.FAILED,
                ErrorCode.SYSTEM_ERROR.getCode(), "reason", LocalDateTime.now()));
        verify(dispatchClaimGuard).release("MSG_COMP_1");
        verify(rocketMQTemplate).syncSend(eq(MqTopics.SMS_LOW), any(MessageDispatchTask.class));
        assertNull(lowSms.getFailReason());
    }
}
