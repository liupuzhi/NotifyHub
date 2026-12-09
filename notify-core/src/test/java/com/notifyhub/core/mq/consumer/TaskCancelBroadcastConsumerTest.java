package com.notifyhub.core.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.batch.TaskCancelChecker;
import com.notifyhub.core.mq.TaskCancelEvent;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class TaskCancelBroadcastConsumerTest {

    private TaskCancelChecker taskCancelChecker;
    private ObjectMapper objectMapper;
    private TaskCancelBroadcastConsumer consumer;

    @BeforeEach
    void setUp() {
        taskCancelChecker = mock(TaskCancelChecker.class);
        objectMapper = new ObjectMapper();
        consumer = new TaskCancelBroadcastConsumer(taskCancelChecker, objectMapper);
    }

    @Test
    void shouldRefreshLocalCancelCacheWhenBroadcastMessageReceived() throws Exception {
        TaskCancelEvent event = TaskCancelEvent.builder()
                .taskId("TASK_BROADCAST_1")
                .cancelledAt("2026-12-09T16:00:00")
                .build();
        MessageExt message = new MessageExt();
        message.setMsgId("MSG_BC_1");
        message.setBody(objectMapper.writeValueAsBytes(event));

        consumer.onMessage(message);

        verify(taskCancelChecker).markLocalCancelled("TASK_BROADCAST_1");
    }

    @Test
    void shouldIgnoreMalformedOrBlankBroadcastMessageSafely() {
        MessageExt malformed = new MessageExt();
        malformed.setMsgId("MSG_BC_BAD");
        malformed.setBody("not-json".getBytes(StandardCharsets.UTF_8));
        assertDoesNotThrow(() -> consumer.onMessage(malformed));

        MessageExt blankTask = new MessageExt();
        blankTask.setMsgId("MSG_BC_BLANK");
        blankTask.setBody("{\"taskId\":\"   \"}".getBytes(StandardCharsets.UTF_8));
        assertDoesNotThrow(() -> consumer.onMessage(blankTask));

        verify(taskCancelChecker, never()).markLocalCancelled(anyString());
    }
}
