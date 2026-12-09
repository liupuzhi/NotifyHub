package com.notifyhub.core.service;

import com.notifyhub.core.batch.BatchTaskStateStore;
import com.notifyhub.core.batch.BatchTaskStats;
import com.notifyhub.core.batch.BatchTaskStatus;
import com.notifyhub.core.batch.TaskCancelChecker;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.config.BatchTaskProperties;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.dto.BatchTaskCancelResp;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.mq.BatchDispatchMessage;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.TaskCancelEvent;
import com.notifyhub.core.risk.BlacklistChecker;
import com.notifyhub.core.risk.SensitiveWordFilter;
import com.notifyhub.core.risk.SmsBillingCalculator;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BatchTaskServiceTest {

    private MsgTemplateMapper msgTemplateMapper;
    private SensitiveWordFilter sensitiveWordFilter;
    private SmsBillingCalculator smsBillingCalculator;
    private BlacklistChecker blacklistChecker;
    private TaskCancelChecker taskCancelChecker;
    private BatchTaskStateStore batchTaskStateStore;
    private RocketMQTemplate rocketMQTemplate;
    private BatchTaskProperties properties;
    private ThreadPoolTaskExecutor batchTaskExecutor;
    private BatchTaskService batchTaskService;

    @BeforeEach
    void setUp() throws Exception {
        msgTemplateMapper = mock(MsgTemplateMapper.class);
        sensitiveWordFilter = new SensitiveWordFilter(new ClassPathResource("sensitive-words.txt"));
        var loadMethod = SensitiveWordFilter.class.getDeclaredMethod("loadWords");
        loadMethod.setAccessible(true);
        loadMethod.invoke(sensitiveWordFilter);

        smsBillingCalculator = new SmsBillingCalculator(3);
        blacklistChecker = mock(BlacklistChecker.class);
        taskCancelChecker = mock(TaskCancelChecker.class);
        batchTaskStateStore = mock(BatchTaskStateStore.class);
        rocketMQTemplate = mock(RocketMQTemplate.class);
        properties = new BatchTaskProperties();
        properties.setChunkSize(3);
        properties.setCancelCheckIntervalLines(2);
        batchTaskExecutor = mock(ThreadPoolTaskExecutor.class);

        SendResult ok = new SendResult();
        ok.setSendStatus(SendStatus.SEND_OK);
        when(rocketMQTemplate.syncSend(anyString(), any(Object.class))).thenReturn(ok);
        when(blacklistChecker.filterBlacklisted(eq("SMS"), any())).thenReturn(Collections.emptySet());
        when(taskCancelChecker.isCancelled(anyString())).thenReturn(false);

        batchTaskService = new BatchTaskService(
                msgTemplateMapper,
                sensitiveWordFilter,
                smsBillingCalculator,
                blacklistChecker,
                taskCancelChecker,
                batchTaskStateStore,
                rocketMQTemplate,
                properties,
                batchTaskExecutor);
    }

    private MsgTemplate promoTemplate() {
        return MsgTemplate.builder()
                .templateCode("SMS_PROMO_TEST")
                .channelType("SMS")
                .priority(2)
                .content("尊敬的${name}，限时优惠码${code}。")
                .status(1)
                .build();
    }

    @Test
    void shouldStreamFilterChunkAndPackFullBatches() throws Exception {
        // 黑名单拦截两个合法手机号，验证扣除黑名单后仍按满 3 条打包成批
        Set<String> blocked = Set.of("13800138002", "13800138005");
        when(blacklistChecker.filterBlacklisted(eq("SMS"), any())).thenAnswer(inv -> {
            Collection<String> receivers = inv.getArgument(1);
            Set<String> hits = new HashSet<>();
            for (String r : receivers) {
                if (blocked.contains(r)) {
                    hits.add(r);
                }
            }
            return hits;
        });

        String csv = """
                receiver,name,code
                13800138001,用户1,A01
                invalid_phone,用户X,A02
                13800138002,黑名单1,A03
                13800138003,用户3,
                13800138004,赌博用户,A04
                13800138005,黑名单2,A05
                13800138006,用户6,%s
                13800138007,用户7,A07
                13800138008,用户8,A08
                13800138009,用户9,A09
                13800138010,用户10,A10
                """.formatted("x".repeat(250));

        Path tempFile = Files.createTempFile("batch-unit-", ".csv");
        Files.writeString(tempFile, csv, StandardCharsets.UTF_8);

        batchTaskService.processStagedFile("TASK_UNIT_1", promoTemplate(), tempFile);

        assertFalse(Files.exists(tempFile), "处理完毕后应清理临时文件");

        ArgumentCaptor<BatchDispatchMessage> msgCaptor = ArgumentCaptor.forClass(BatchDispatchMessage.class);
        verify(rocketMQTemplate, times(2))
                .syncSend(eq(MqTopics.SMS_LOW_BATCH_DESTINATION), msgCaptor.capture());

        List<BatchDispatchMessage> batches = msgCaptor.getAllValues();
        assertEquals(2, batches.size());
        assertEquals(1, batches.get(0).getBatchNo());
        assertEquals(3, batches.get(0).getItems().size());
        assertEquals(2, batches.get(1).getBatchNo());
        assertEquals(2, batches.get(1).getItems().size());
        assertEquals(2, batches.get(0).getPriority());
        assertEquals("尊敬的用户1，限时优惠码A01。", batches.get(0).getItems().get(0).getRenderedContent());

        ArgumentCaptor<BatchTaskStats> statsCaptor = ArgumentCaptor.forClass(BatchTaskStats.class);
        verify(batchTaskStateStore).markCompleted(eq("TASK_UNIT_1"), statsCaptor.capture());
        BatchTaskStats stats = statsCaptor.getValue();
        assertEquals(11, stats.getTotalLines());
        assertEquals(5, stats.getValidCount());
        assertEquals(4, stats.getInvalidCount());
        assertEquals(2, stats.getBlacklistedCount());
        assertEquals(2, stats.getDispatchedBatches());
        assertEquals(5, stats.getDispatchedItems());
    }

    @Test
    void shouldStopReadingAndDispatchingImmediatelyWhenCancelled() throws Exception {
        properties.setChunkSize(2);
        properties.setCancelCheckIntervalLines(1);

        // 第 1 批投递完毕后触发撤回标记
        AtomicInteger sentBatches = new AtomicInteger();
        when(rocketMQTemplate.syncSend(eq(MqTopics.SMS_LOW_BATCH_DESTINATION), any(Object.class)))
                .thenAnswer(inv -> {
                    sentBatches.incrementAndGet();
                    SendResult ok = new SendResult();
                    ok.setSendStatus(SendStatus.SEND_OK);
                    return ok;
                });
        when(taskCancelChecker.isCancelled("TASK_CANCEL_1"))
                .thenAnswer(inv -> sentBatches.get() >= 1);

        StringBuilder sb = new StringBuilder("receiver,name,code\n");
        for (int i = 0; i < 20; i++) {
            sb.append(String.format("13800138%03d,用户%d,C%02d%n", i, i, i));
        }
        Path tempFile = Files.createTempFile("batch-cancel-", ".csv");
        Files.writeString(tempFile, sb.toString(), StandardCharsets.UTF_8);

        batchTaskService.processStagedFile("TASK_CANCEL_1", promoTemplate(), tempFile);

        assertFalse(Files.exists(tempFile));
        assertEquals(1, sentBatches.get(), "撤回后不得再继续投递后续分片");
        verify(batchTaskStateStore).markCancelled(eq("TASK_CANCEL_1"), any(BatchTaskStats.class));
    }

    @Test
    void shouldMarkFailedAndCleanTempFileWhenMqSendFails() throws Exception {
        when(rocketMQTemplate.syncSend(anyString(), any(Object.class)))
                .thenThrow(new RuntimeException("broker unavailable"));

        Path tempFile = Files.createTempFile("batch-fail-", ".csv");
        Files.writeString(tempFile, "receiver,name,code\n13800138000,张三,888\n", StandardCharsets.UTF_8);

        batchTaskService.processStagedFile("TASK_FAIL_1", promoTemplate(), tempFile);

        assertFalse(Files.exists(tempFile));
        verify(batchTaskStateStore).markFailed(eq("TASK_FAIL_1"), any(BatchTaskStats.class), eq("broker unavailable"));
    }

    @Test
    void shouldRejectInvalidSubmitParametersAndNonSmsTemplates() {
        MockMultipartFile emptyFile = new MockMultipartFile("file", "empty.csv", "text/csv", new byte[0]);
        MockMultipartFile validFile = new MockMultipartFile(
                "file", "users.csv", "text/csv", "13800138000\n".getBytes(StandardCharsets.UTF_8));

        BizException blankCode = assertThrows(BizException.class,
                () -> batchTaskService.submitBatchSend(validFile, "  "));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), blankCode.getCode());

        BizException emptyEx = assertThrows(BizException.class,
                () -> batchTaskService.submitBatchSend(emptyFile, "SMS_PROMO_TEST"));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), emptyEx.getCode());

        when(msgTemplateMapper.selectByTemplateCode("MISSING")).thenReturn(null);
        BizException missingEx = assertThrows(BizException.class,
                () -> batchTaskService.submitBatchSend(validFile, "MISSING"));
        assertEquals(ErrorCode.TEMPLATE_NOT_FOUND.getCode(), missingEx.getCode());

        when(msgTemplateMapper.selectByTemplateCode("DISABLED")).thenReturn(MsgTemplate.builder()
                .templateCode("DISABLED").channelType("SMS").priority(2).content("hi").status(0).build());
        BizException disabledEx = assertThrows(BizException.class,
                () -> batchTaskService.submitBatchSend(validFile, "DISABLED"));
        assertEquals(ErrorCode.TEMPLATE_DISABLED.getCode(), disabledEx.getCode());

        when(msgTemplateMapper.selectByTemplateCode("EMAIL_TPL")).thenReturn(MsgTemplate.builder()
                .templateCode("EMAIL_TPL").channelType("EMAIL").priority(2).content("hi").status(1).build());
        BizException emailEx = assertThrows(BizException.class,
                () -> batchTaskService.submitBatchSend(validFile, "EMAIL_TPL"));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), emailEx.getCode());
    }

    @Test
    void shouldFailFastAndMarkFailedWhenExecutorRejectsTask() {
        when(msgTemplateMapper.selectByTemplateCode("SMS_PROMO_TEST")).thenReturn(promoTemplate());
        doThrow(new RejectedExecutionException("queue full")).when(batchTaskExecutor).execute(any(Runnable.class));

        MockMultipartFile validFile = new MockMultipartFile(
                "file", "users.csv", "text/csv", "receiver,name,code\n13800138000,张三,123\n".getBytes(StandardCharsets.UTF_8));

        BizException ex = assertThrows(BizException.class,
                () -> batchTaskService.submitBatchSend(validFile, "SMS_PROMO_TEST"));
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), ex.getCode());
        verify(batchTaskStateStore).markFailed(anyString(), any(BatchTaskStats.class), anyString());
        assertTrue(ex.getMessage().contains("繁忙"));
    }

    @Test
    void shouldCancelTaskPersistFlagUpdateStateAndBroadcast() {
        String taskId = "TASK_CANCEL_OK";
        when(batchTaskStateStore.exists(taskId)).thenReturn(true);
        when(taskCancelChecker.markCancelled(taskId)).thenReturn(true);

        BatchTaskCancelResp resp = batchTaskService.cancelTask(" " + taskId + " ");

        assertEquals(taskId, resp.getTaskId());
        assertEquals(BatchTaskStatus.CANCELLED.name(), resp.getStatus());
        assertNotNull(resp.getCancelledAt());
        assertFalse(resp.isAlreadyCancelled());
        assertTrue(resp.isBroadcastSent());

        verify(taskCancelChecker).markCancelled(taskId);
        verify(batchTaskStateStore).markCancelledStatus(taskId);
        ArgumentCaptor<TaskCancelEvent> eventCaptor = ArgumentCaptor.forClass(TaskCancelEvent.class);
        verify(rocketMQTemplate).syncSend(eq(MqTopics.TASK_CANCEL), eventCaptor.capture());
        assertEquals(taskId, eventCaptor.getValue().getTaskId());
        assertEquals(resp.getCancelledAt(), eventCaptor.getValue().getCancelledAt());
    }

    @Test
    void shouldBeIdempotentOnRepeatedCancelAndStillRebroadcast() {
        String taskId = "TASK_CANCEL_REPEAT";
        when(batchTaskStateStore.exists(taskId)).thenReturn(false);
        when(taskCancelChecker.hasCancelFlag(taskId)).thenReturn(true);
        when(taskCancelChecker.markCancelled(taskId)).thenReturn(false);

        BatchTaskCancelResp resp = batchTaskService.cancelTask(taskId);

        assertEquals(BatchTaskStatus.CANCELLED.name(), resp.getStatus());
        assertTrue(resp.isAlreadyCancelled());
        assertTrue(resp.isBroadcastSent());
        verify(rocketMQTemplate).syncSend(eq(MqTopics.TASK_CANCEL), any(TaskCancelEvent.class));
    }

    @Test
    void shouldDegradeGracefullyWhenCancelBroadcastFails() {
        String taskId = "TASK_BROADCAST_FAIL";
        when(batchTaskStateStore.exists(taskId)).thenReturn(true);
        when(taskCancelChecker.markCancelled(taskId)).thenReturn(true);
        when(rocketMQTemplate.syncSend(eq(MqTopics.TASK_CANCEL), any(Object.class)))
                .thenThrow(new RuntimeException("broker down"));

        BatchTaskCancelResp resp = batchTaskService.cancelTask(taskId);

        assertEquals(taskId, resp.getTaskId());
        assertEquals(BatchTaskStatus.CANCELLED.name(), resp.getStatus());
        assertFalse(resp.isAlreadyCancelled());
        assertFalse(resp.isBroadcastSent());
        verify(batchTaskStateStore).markCancelledStatus(taskId);
    }

    @Test
    void shouldRejectCancelForBlankOrNonExistentTask() {
        BizException blankEx = assertThrows(BizException.class, () -> batchTaskService.cancelTask("  "));
        assertEquals(ErrorCode.BAD_REQUEST.getCode(), blankEx.getCode());

        when(batchTaskStateStore.exists("TASK_MISSING")).thenReturn(false);
        when(taskCancelChecker.hasCancelFlag("TASK_MISSING")).thenReturn(false);
        BizException missingEx = assertThrows(BizException.class, () -> batchTaskService.cancelTask("TASK_MISSING"));
        assertEquals(ErrorCode.TASK_NOT_FOUND.getCode(), missingEx.getCode());
        verify(taskCancelChecker, never()).markCancelled(anyString());
        verify(rocketMQTemplate, never()).syncSend(eq(MqTopics.TASK_CANCEL), any(Object.class));
    }

    @Test
    void shouldFailWhenPersistingCancelFlagToRedisThrows() {
        String taskId = "TASK_REDIS_ERR";
        when(batchTaskStateStore.exists(taskId)).thenReturn(true);
        when(taskCancelChecker.markCancelled(taskId)).thenThrow(new RuntimeException("redis timeout"));

        BizException ex = assertThrows(BizException.class, () -> batchTaskService.cancelTask(taskId));
        assertEquals(ErrorCode.SYSTEM_ERROR.getCode(), ex.getCode());
        verify(rocketMQTemplate, never()).syncSend(eq(MqTopics.TASK_CANCEL), any(Object.class));
    }
}
