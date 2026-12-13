package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.dto.SmsCallbackReq;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.mq.MessageDispatchExecutor;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.mq.MqTopics;
import com.notifyhub.core.mq.MsgLogEvent;
import com.notifyhub.core.mq.MsgLogEventPublisher;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V5 阶段 5.3 全链路乱序与 5 次重放专项集成测试：
 * 串联 {@code POST /api/v1/messages/send} → {@link MessageDispatchExecutor}（开启 20 事件上报延迟）
 * → 嵌入式模拟 {@code VENDOR_A}（{@code callbackDelayMs=0} 立即回调 30）→ {@code POST /api/v1/callback/sms}
 * → {@link LogArchiveService}（真实 MySQL 攒批落库与单向状态机）。
 *
 * <p>验证要点：</p>
 * <ol>
 *   <li>{@code 30 已送达} 回调早于延迟后的 {@code 20 通道已受理} 到达并率先落盘，迟到 {@code 20}
 *       在后续批次被单向状态机精准丢弃，零状态回退且零误重投；</li>
 *   <li>对已送达记录连续重放 5 次回调（含 {@code 40}/{@code 20}/{@code 30} 混合、伪造供应商字段、
 *       并发同批聚合与仅 {@code vendorMsgId} 四种维度），MySQL 终态稳稳停留在 {@code 30} 且零脏写。</li>
 * </ol>
 */
@SpringBootTest(properties = {
        "notify.log-bus.enabled=true",
        "notify.log-bus.vendor-accepted-event-delay-ms=500"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class LogBusOutOfOrderAndReplayIntegrationTest {

    private static final String BIZ_PREFIX = "BIZ_V5_OOO_IT_";
    private static final String EXPECTED_VENDOR_MSG_ID = "VA_V5_OOO_IT_001";

    private static HttpServer mockVendorServer;
    private static int mockPort;
    private static final AtomicReference<Runnable> onVendorAcceptedHook = new AtomicReference<>();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MessageDispatchExecutor dispatchExecutor;

    @Autowired
    private CallbackService callbackService;

    @Autowired
    private LogArchiveService logArchiveService;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private TemplateCacheService templateCacheService;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @MockitoSpyBean
    private RocketMQTemplate rocketMQTemplate;

    @MockitoBean
    private MsgLogEventPublisher msgLogEventPublisher;

    private final List<String> createdMessageIds = new ArrayList<>();
    private final List<String> createdBizIds = new ArrayList<>();
    private final CopyOnWriteArrayList<PublishedEntry> publishedLogEvents = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void startMockVendorServer() throws IOException {
        mockVendorServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockPort = mockVendorServer.getAddress().getPort();
        mockVendorServer.createContext("/mock/vendor-a/send", exchange -> {
            exchange.getRequestBody().readAllBytes();
            Runnable hook = onVendorAcceptedHook.get();
            if (hook != null) {
                hook.run();
            }
            byte[] resp = ("{\"vendorMsgId\":\"" + EXPECTED_VENDOR_MSG_ID + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        mockVendorServer.setExecutor(Executors.newCachedThreadPool());
        mockVendorServer.start();
    }

    @AfterAll
    static void stopMockVendorServer() {
        if (mockVendorServer != null) {
            mockVendorServer.stop(0);
        }
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("notify.vendor.vendor-a-url", () -> "http://127.0.0.1:" + mockPort + "/mock/vendor-a/send");
        registry.add("notify.vendor.vendor-b-url", () -> "http://127.0.0.1:" + mockPort + "/mock/vendor-b/send");
    }

    @BeforeEach
    void setUp() {
        onVendorAcceptedHook.set(null);
        publishedLogEvents.clear();
        createdMessageIds.clear();
        createdBizIds.clear();
        circuitBreakerRegistry.circuitBreaker("vendorA").reset();
        clearInvocations(rocketMQTemplate, msgLogEventPublisher);

        doAnswer(inv -> {
            MsgLogEvent event = inv.getArgument(0);
            publishedLogEvents.add(new PublishedEntry(event, System.nanoTime()));
            return null;
        }).when(msgLogEventPublisher).publish(any(MsgLogEvent.class));

        doAnswer(inv -> {
            MsgLogEvent event = inv.getArgument(0);
            publishedLogEvents.add(new PublishedEntry(event, System.nanoTime()));
            return true;
        }).when(msgLogEventPublisher).publishQuietly(any(MsgLogEvent.class));
    }

    @AfterEach
    void cleanup() {
        onVendorAcceptedHook.set(null);
        for (String bizId : createdBizIds) {
            stringRedisTemplate.delete(RedisKeys.idempotencyKey(bizId));
        }
        for (String msgId : createdMessageIds) {
            stringRedisTemplate.delete(RedisKeys.dispatchClaimKey(msgId));
        }
        msgRecordMapper.delete(Wrappers.<MsgRecord>lambdaQuery()
                .likeRight(MsgRecord::getBizId, BIZ_PREFIX));
        templateCacheService.evictAllLayers("SMS_LOGIN_OTP");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldDeliverStatus30BeforeDelayedStatus20AndResistFiveMixedReplaysWithoutRollbackOrDirtyWrite()
            throws Exception {
        SendResult sendOk = new SendResult();
        sendOk.setSendStatus(SendStatus.SEND_OK);
        doReturn(sendOk).when(rocketMQTemplate).syncSend(eq(MqTopics.SMS_HIGH), any(Message.class), anyLong());

        String bizId = BIZ_PREFIX + "001";
        createdBizIds.add(bizId);

        // 1. 发送入口：零同步写 MySQL，向业务主题与 MSG_LOG_TOPIC 投递 10(CREATE)
        MvcResult sendResult = mockMvc.perform(post("/api/v1/messages/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bizId": "%s",
                                  "templateCode": "SMS_LOGIN_OTP",
                                  "receiver": "13800138000",
                                  "params": {"code": "530001"}
                                }
                                """.formatted(bizId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.status").value(MsgStatus.ACCEPTED))
                .andReturn();

        JsonNode root = objectMapper.readTree(sendResult.getResponse().getContentAsString());
        String messageId = root.path("data").path("messageId").asText();
        assertNotNull(messageId);
        createdMessageIds.add(messageId);
        assertNull(msgRecordMapper.selectByMessageId(messageId), "V5 入口不得同步写库");

        ArgumentCaptor<Message<MessageDispatchTask>> taskCaptor = ArgumentCaptor.forClass(Message.class);
        verify(rocketMQTemplate).syncSend(eq(MqTopics.SMS_HIGH), taskCaptor.capture(), anyLong());
        MessageDispatchTask dispatchedTask = taskCaptor.getValue().getPayload();

        // 2. 模拟 mock-vendor callbackDelayMs=0：受理后立刻异步推送 30 已送达回调；
        //    同时 MessageDispatchExecutor 在上报 20 前延迟 500ms，稳定制造「30 先于 20」乱序
        ExecutorService callbackPool = Executors.newSingleThreadExecutor();
        CountDownLatch callbackPublished = new CountDownLatch(1);
        onVendorAcceptedHook.set(() -> callbackPool.execute(() -> {
            try {
                SmsCallbackReq cb = new SmsCallbackReq();
                cb.setVendorCode("VENDOR_A");
                cb.setMessageId(messageId);
                cb.setVendorMsgId(EXPECTED_VENDOR_MSG_ID);
                cb.setDelivered(true);
                callbackService.handleSmsCallback(cb);
            } finally {
                callbackPublished.countDown();
            }
        }));

        try {
            assertTrue(dispatchExecutor.sendAndUpdate(dispatchedTask));
            assertTrue(callbackPublished.await(5, TimeUnit.SECONDS), "异步 30 回调应及时投递");
        } finally {
            callbackPool.shutdownNow();
        }

        // 断言事件实际抵达 MSG_LOG_TOPIC 的顺序严格为 10(CREATE) -> 30(DELIVERED) -> 20(VENDOR_ACCEPTED)
        assertEquals(3, publishedLogEvents.size());
        PublishedEntry e10 = publishedLogEvents.get(0);
        PublishedEntry e30 = publishedLogEvents.get(1);
        PublishedEntry e20 = publishedLogEvents.get(2);
        assertEquals(MsgStatus.ACCEPTED, e10.event().getStatus());
        assertEquals(MsgStatus.DELIVERED, e30.event().getStatus());
        assertEquals(MsgStatus.VENDOR_ACCEPTED, e20.event().getStatus());
        long delayGapMs = TimeUnit.NANOSECONDS.toMillis(e20.nanoTime() - e30.nanoTime());
        assertTrue(delayGapMs >= 200L, "20 事件应明显晚于 30 事件到达（受乱序演练延迟控制），实际差值=" + delayGapMs + "ms");

        // 3. 批次 1 落库 [10, 30]：数据库直接落地为 30 已送达
        logArchiveService.archiveBatch(List.of(e10.event(), e30.event()));
        MsgRecord afterBatch1 = msgRecordMapper.selectByMessageId(messageId);
        assertNotNull(afterBatch1);
        assertEquals(MsgStatus.DELIVERED, afterBatch1.getStatus());
        assertEquals("VENDOR_A", afterBatch1.getVendorCode());
        assertEquals(EXPECTED_VENDOR_MSG_ID, afterBatch1.getVendorMsgId());
        assertNull(afterBatch1.getFailReason());
        assertNull(afterBatch1.getErrorCode());

        // 4. 批次 2 落库迟到的 [20]：单向状态机拦截丢弃，staleIgnored + 1，零重投，状态稳守 30
        LogArchiveService.PersistStats statsBeforeLate20 = logArchiveService.snapshotStats();
        logArchiveService.archiveBatch(List.of(e20.event()));
        LogArchiveService.PersistStats statsAfterLate20 = logArchiveService.snapshotStats();

        assertEquals(statsBeforeLate20.staleTransitionsIgnored() + 1, statsAfterLate20.staleTransitionsIgnored());
        assertEquals(statsBeforeLate20.outOfOrderRedelivered(), statsAfterLate20.outOfOrderRedelivered());
        assertEquals(MsgStatus.DELIVERED, msgRecordMapper.selectByMessageId(messageId).getStatus());

        // 5. 连续 5 次跨批次重放回调（夹杂 40 失败、20 受理、30 重复及伪造 VENDOR_B 脏数据）经真实 /api/v1/callback/sms
        int[] replayStatuses = {40, 20, 30, 40, 20};
        LogArchiveService.PersistStats statsBeforeSeqReplay = logArchiveService.snapshotStats();
        for (int i = 0; i < replayStatuses.length; i++) {
            publishedLogEvents.clear();
            int targetStatus = replayStatuses[i];
            boolean delivered = targetStatus == MsgStatus.DELIVERED;
            String spoofVendor = (i >= 3) ? "VENDOR_B" : "VENDOR_A";
            String spoofVendorMsgId = (i >= 3) ? "VB_SPOOF_999" : EXPECTED_VENDOR_MSG_ID;
            String failReasonJson = targetStatus == MsgStatus.FAILED ? "\"重放失败干扰#" + (i + 1) + "\"" : "null";

            mockMvc.perform(post("/api/v1/callback/sms")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "vendorCode": "%s",
                                      "messageId": "%s",
                                      "vendorMsgId": "%s",
                                      "delivered": %s,
                                      "status": %d,
                                      "failReason": %s
                                    }
                                    """.formatted(spoofVendor, messageId, spoofVendorMsgId, delivered, targetStatus, failReasonJson)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));

            assertEquals(1, publishedLogEvents.size());
            logArchiveService.archiveBatch(List.of(publishedLogEvents.get(0).event()));
        }

        LogArchiveService.PersistStats statsAfterSeqReplay = logArchiveService.snapshotStats();
        assertEquals(statsBeforeSeqReplay.staleTransitionsIgnored() + 5,
                statsAfterSeqReplay.staleTransitionsIgnored(), "5 次跨批次干扰重放应全部被单向状态机丢弃");

        // 6. 并发突发 5 次同批重放（仅传 vendorMsgId，不含 messageId）：批次内 5 -> 1 合并后被 DB 终态拦截
        publishedLogEvents.clear();
        for (int targetStatus : new int[]{40, 20, 40, 30, 20}) {
            boolean delivered = targetStatus == MsgStatus.DELIVERED;
            String failReasonJson = targetStatus == MsgStatus.FAILED ? "\"同批vendorMsgId干扰\"" : "null";
            mockMvc.perform(post("/api/v1/callback/sms")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "vendorCode": "VENDOR_A",
                                      "vendorMsgId": "%s",
                                      "delivered": %s,
                                      "status": %d,
                                      "failReason": %s
                                    }
                                    """.formatted(EXPECTED_VENDOR_MSG_ID, delivered, targetStatus, failReasonJson)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()));
        }
        assertEquals(5, publishedLogEvents.size());

        LogArchiveService.PersistStats statsBeforeBurst = logArchiveService.snapshotStats();
        logArchiveService.archiveBatch(publishedLogEvents.stream().map(PublishedEntry::event).toList());
        LogArchiveService.PersistStats statsAfterBurst = logArchiveService.snapshotStats();

        assertEquals(statsBeforeBurst.mergedEvents() + 1, statsAfterBurst.mergedEvents(),
                "同批 5 条针对同一 vendorMsgId 的重放事件应先在内存合并为 1 条");
        assertEquals(statsBeforeBurst.staleTransitionsIgnored() + 1, statsAfterBurst.staleTransitionsIgnored());
        verify(msgLogEventPublisher, never()).publishDelayed(any(), anyInt());

        // 7. 查库与查单接口双重核验：状态稳守 30 已送达，零回退、零伪造字段脏写
        MsgRecord finalRecord = msgRecordMapper.selectByMessageId(messageId);
        assertEquals(MsgStatus.DELIVERED, finalRecord.getStatus());
        assertEquals("VENDOR_A", finalRecord.getVendorCode());
        assertEquals(EXPECTED_VENDOR_MSG_ID, finalRecord.getVendorMsgId());
        assertNull(finalRecord.getFailReason());
        assertNull(finalRecord.getErrorCode());

        mockMvc.perform(get("/api/v1/messages/{messageId}", messageId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.status").value(MsgStatus.DELIVERED))
                .andExpect(jsonPath("$.data.vendorCode").value("VENDOR_A"))
                .andExpect(jsonPath("$.data.vendorMsgId").value(EXPECTED_VENDOR_MSG_ID))
                .andExpect(jsonPath("$.data.failReason").doesNotExist());
    }

    private record PublishedEntry(MsgLogEvent event, long nanoTime) {
    }
}
