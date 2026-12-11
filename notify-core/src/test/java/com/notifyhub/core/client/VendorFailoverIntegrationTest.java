package com.notifyhub.core.client;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.channel.ChannelSendResult;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.config.RestClientConfig;
import com.notifyhub.core.config.VendorProperties;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.mq.ConsumerSendBridge;
import com.notifyhub.core.mq.MessageDispatchExecutor;
import com.notifyhub.core.mq.MessageDispatchTask;
import com.notifyhub.core.service.DeliveryReconciler;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V4 容灾链路全栈集成测试：
 * 启动本地嵌入式 HTTP 服务模拟 VENDOR_A / VENDOR_B，验证：
 * <ol>
 *   <li>HttpClient 5 独立连接池物理隔离（VENDOR_A 连接池打满不阻塞 VENDOR_B）；</li>
 *   <li>Resilience4j AOP 熔断器 CLOSED → OPEN → HALF_OPEN → CLOSED 全生命周期与无感切流；</li>
 *   <li>慢调用比例触发熔断后毫秒级切流至 VENDOR_B，且 MySQL 流水持久化实际 vendor_code；</li>
 *   <li>主/备通道超时（5003）防双发落 45，且备通道超时精确反查 VENDOR_B 收敛为 30。</li>
 * </ol>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class VendorFailoverIntegrationTest {

    private static HttpServer mockServer;
    private static int mockPort;
    private static final AtomicInteger vendorAStatus = new AtomicInteger(200);
    private static final AtomicInteger vendorBStatus = new AtomicInteger(200);
    private static final AtomicLong vendorADelayMs = new AtomicLong(0);
    private static final AtomicInteger vendorAHits = new AtomicInteger(0);
    private static final AtomicInteger vendorBHits = new AtomicInteger(0);
    private static final AtomicInteger vendorAQueryHits = new AtomicInteger(0);
    private static final AtomicInteger vendorBQueryHits = new AtomicInteger(0);
    private static final AtomicInteger seq = new AtomicInteger(0);

    @Autowired
    private SmsVendorGateway smsVendorGateway;

    @Autowired
    private MessageDispatchExecutor dispatchExecutor;

    @Autowired
    private ConsumerSendBridge consumerSendBridge;

    @Autowired
    private DeliveryReconciler deliveryReconciler;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @Autowired
    @Qualifier(RestClientConfig.VENDOR_A_CONNECTION_MANAGER)
    private PoolingHttpClientConnectionManager vendorAConnectionManager;

    @Autowired
    @Qualifier(RestClientConfig.VENDOR_B_CONNECTION_MANAGER)
    private PoolingHttpClientConnectionManager vendorBConnectionManager;

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) throws IOException {
        if (mockServer == null) {
            mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            mockServer.setExecutor(Executors.newFixedThreadPool(16));

            mockServer.createContext("/mock/vendor-a/send", exchange -> {
                vendorAHits.incrementAndGet();
                sleepQuietly(vendorADelayMs.get());
                int status = vendorAStatus.get();
                if (status == 200) {
                    writeJson(exchange, 200, "{\"vendorMsgId\":\"VA_" + seq.incrementAndGet() + "\"}");
                } else {
                    writeJson(exchange, status, "{\"message\":\"vendorA simulated error " + status + "\"}");
                }
            });

            mockServer.createContext("/mock/vendor-b/send", exchange -> {
                vendorBHits.incrementAndGet();
                int status = vendorBStatus.get();
                if (status == 200) {
                    writeJson(exchange, 200, "{\"vendorMsgId\":\"VB_" + seq.incrementAndGet() + "\"}");
                } else {
                    writeJson(exchange, status, "{\"message\":\"vendorB simulated error " + status + "\"}");
                }
            });

            mockServer.createContext("/mock/vendor-a/messages/", exchange -> {
                vendorAQueryHits.incrementAndGet();
                String messageId = lastPathSegment(exchange.getRequestURI().getPath());
                writeJson(exchange, 200,
                        "{\"vendorCode\":\"VENDOR_A\",\"messageId\":\"" + messageId
                                + "\",\"deliveryStatus\":\"NOT_FOUND\"}");
            });

            mockServer.createContext("/mock/vendor-b/messages/", exchange -> {
                vendorBQueryHits.incrementAndGet();
                String messageId = lastPathSegment(exchange.getRequestURI().getPath());
                writeJson(exchange, 200,
                        "{\"vendorCode\":\"VENDOR_B\",\"messageId\":\"" + messageId
                                + "\",\"vendorMsgId\":\"VB_RECON_" + messageId
                                + "\",\"deliveryStatus\":\"DELIVERED\"}");
            });

            mockServer.start();
            mockPort = mockServer.getAddress().getPort();
        }

        registry.add("notify.vendor.vendor-a-url", () -> "http://127.0.0.1:" + mockPort + "/mock/vendor-a/send");
        registry.add("notify.vendor.vendor-b-url", () -> "http://127.0.0.1:" + mockPort + "/mock/vendor-b/send");
        registry.add("notify.vendor.vendor-a-query-url",
                () -> "http://127.0.0.1:" + mockPort + "/mock/vendor-a/messages/{messageId}");
        registry.add("notify.vendor.vendor-b-query-url",
                () -> "http://127.0.0.1:" + mockPort + "/mock/vendor-b/messages/{messageId}");
        registry.add("notify.status.vendor-query-enabled", () -> "true");
        // 测试中收窄慢调用阈值至 120ms，使慢调用熔断演练可在百毫秒级确定性验证
        registry.add("resilience4j.circuitbreaker.instances.vendorA.slow-call-duration-threshold", () -> "120ms");
    }

    @AfterAll
    static void stopServer() {
        if (mockServer != null) {
            mockServer.stop(0);
            mockServer = null;
        }
    }

    @BeforeEach
    void setUp() {
        resetMockState();
        circuitBreakerRegistry.circuitBreaker(SmsVendorGateway.VENDOR_A_CIRCUIT_BREAKER).reset();
    }

    @AfterEach
    void tearDown() {
        resetMockState();
        circuitBreakerRegistry.circuitBreaker(SmsVendorGateway.VENDOR_A_CIRCUIT_BREAKER).reset();
    }

    private void resetMockState() {
        vendorAStatus.set(200);
        vendorBStatus.set(200);
        vendorADelayMs.set(0);
        vendorAHits.set(0);
        vendorBHits.set(0);
        vendorAQueryHits.set(0);
        vendorBQueryHits.set(0);
    }

    @Test
    void shouldIsolateVendorConnectionPoolsSoSaturatedVendorADoesNotBlockVendorB() throws Exception {
        assertNotSame(vendorAConnectionManager, vendorBConnectionManager, "主备通道必须使用独立连接池管理器");
        assertEquals(64, vendorAConnectionManager.getMaxTotal());
        assertEquals(64, vendorAConnectionManager.getDefaultMaxPerRoute());
        assertEquals(64, vendorBConnectionManager.getMaxTotal());
        assertEquals(64, vendorBConnectionManager.getDefaultMaxPerRoute());
        assertTrue(AopUtils.isAopProxy(smsVendorGateway), "SmsVendorGateway 必须由 Spring AOP 代理以生效 @CircuitBreaker");

        // 用极小容量独立池（VENDOR_A 仅 1 连接，借用等待 120ms）实测：VENDOR_A 池被占满时 VENDOR_B 零阻塞
        VendorProperties props = new VendorProperties();
        props.setVendorAUrl("http://127.0.0.1:" + mockPort + "/mock/vendor-a/send");
        props.setVendorBUrl("http://127.0.0.1:" + mockPort + "/mock/vendor-b/send");
        props.getVendorA().setMaxTotal(1);
        props.getVendorA().setMaxPerRoute(1);
        props.getVendorA().setConnectionRequestTimeoutMs(120);
        props.getVendorA().setReadTimeoutMs(3000);
        props.getVendorB().setMaxTotal(4);
        props.getVendorB().setMaxPerRoute(4);
        props.getVendorB().setConnectionRequestTimeoutMs(1000);
        props.getVendorB().setReadTimeoutMs(3000);

        try (PoolingHttpClientConnectionManager cmA = RestClientConfig.buildConnectionManager(props, props.getVendorA());
             PoolingHttpClientConnectionManager cmB = RestClientConfig.buildConnectionManager(props, props.getVendorB());
             CloseableHttpClient clientA = RestClientConfig.buildHttpClient(cmA, props, props.getVendorA());
             CloseableHttpClient clientB = RestClientConfig.buildHttpClient(cmB, props, props.getVendorB())) {

            VendorClient isolatedClient = new VendorClient(
                    RestClientConfig.buildRestClient(RestClient.builder(), clientA),
                    RestClientConfig.buildRestClient(RestClient.builder(), clientB),
                    props);

            vendorADelayMs.set(700);
            ExecutorService executor = Executors.newFixedThreadPool(2);
            CountDownLatch started = new CountDownLatch(1);
            try {
                Future<String> slowPrimary = executor.submit(() -> {
                    started.countDown();
                    return isolatedClient.sendViaVendorA("MSG_POOL_1", "13800138000", "慢请求占满A池");
                });
                assertTrue(started.await(2, TimeUnit.SECONDS));
                // 等待首条请求稳定占住 A 池唯一连接
                Thread.sleep(100);

                // A 池已满：第二条 A 请求应在 connectionRequestTimeoutMs(120ms) 后快速失败为 VENDOR_UNREACHABLE
                VendorCallException poolExhausted = assertThrows(VendorCallException.class,
                        () -> isolatedClient.sendViaVendorA("MSG_POOL_2", "13800138000", "池满快速失败"));
                assertEquals(ErrorCode.VENDOR_UNREACHABLE.getCode(), poolExhausted.getCode());
                assertEquals(VendorClient.VENDOR_A_CODE, poolExhausted.getVendorCode());

                // 同一时刻 B 池完全空闲，应毫秒级直接成功
                long startNanos = System.nanoTime();
                String vendorBMsgId = isolatedClient.sendViaVendorB("MSG_POOL_B", "13800138000", "备通道无阻塞");
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                assertTrue(vendorBMsgId.startsWith("VB_"));
                assertTrue(elapsedMs < 300, "VENDOR_B 独立连接池不应受 VENDOR_A 阻塞影响，实际耗时=" + elapsedMs + "ms");

                assertTrue(slowPrimary.get(3, TimeUnit.SECONDS).startsWith("VA_"));
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void shouldTripOnVendorAFailuresFailoverToVendorBRecordActualVendorAndRecover() {
        CircuitBreaker vendorACb = circuitBreakerRegistry.circuitBreaker(SmsVendorGateway.VENDOR_A_CIRCUIT_BREAKER);

        // 1. 初始正常态：走 VENDOR_A，流水记录 VENDOR_A
        dispatchSingleSms("MSG_V4_OK_1");
        MsgRecord okRecord = msgRecordMapper.selectByMessageId("MSG_V4_OK_1");
        assertEquals(MsgStatus.VENDOR_ACCEPTED, okRecord.getStatus());
        assertEquals(VendorClient.VENDOR_A_CODE, okRecord.getVendorCode());
        assertTrue(okRecord.getVendorMsgId().startsWith("VA_"));
        assertEquals(CircuitBreaker.State.CLOSED, vendorACb.getState());

        // 2. 注入 VENDOR_A HTTP 500 故障：再发 9 条凑足最小样本 10（9/10=90% >= 50%）触发 OPEN，
        //    故障检测窗口内每条均无感降级到 VENDOR_B 成功受理
        vendorAStatus.set(500);
        for (int i = 1; i <= 9; i++) {
            String msgId = "MSG_V4_FAIL_" + i;
            dispatchSingleSms(msgId);
            MsgRecord record = msgRecordMapper.selectByMessageId(msgId);
            assertEquals(MsgStatus.VENDOR_ACCEPTED, record.getStatus());
            assertEquals(VendorClient.VENDOR_B_CODE, record.getVendorCode());
            assertTrue(record.getVendorMsgId().startsWith("VB_"));
        }

        assertEquals(CircuitBreaker.State.OPEN, vendorACb.getState(), "失败率达到 90% 后应跳闸为 OPEN");
        assertEquals(10, vendorAHits.get());
        assertEquals(9, vendorBHits.get());

        // 3. OPEN 状态下继续发 5 条：零请求穿透至 VENDOR_A，直接切流 VENDOR_B
        for (int i = 1; i <= 5; i++) {
            String msgId = "MSG_V4_OPEN_" + i;
            dispatchSingleSms(msgId);
            MsgRecord record = msgRecordMapper.selectByMessageId(msgId);
            assertEquals(MsgStatus.VENDOR_ACCEPTED, record.getStatus());
            assertEquals(VendorClient.VENDOR_B_CODE, record.getVendorCode());
            assertTrue(record.getVendorMsgId().startsWith("VB_"));
        }
        assertEquals(10, vendorAHits.get(), "OPEN 状态不得放行任何请求到 VENDOR_A");
        assertEquals(14, vendorBHits.get());
        assertEquals(5L, vendorACb.getMetrics().getNumberOfNotPermittedCalls());

        // 4. 恢复 VENDOR_A 并切入 HALF_OPEN，放行 5 次探测成功后自动回切 CLOSED
        vendorAStatus.set(200);
        vendorACb.transitionToHalfOpenState();
        for (int i = 1; i <= 5; i++) {
            String msgId = "MSG_V4_PROBE_" + i;
            dispatchSingleSms(msgId);
            MsgRecord record = msgRecordMapper.selectByMessageId(msgId);
            assertEquals(MsgStatus.VENDOR_ACCEPTED, record.getStatus());
            assertEquals(VendorClient.VENDOR_A_CODE, record.getVendorCode());
            assertTrue(record.getVendorMsgId().startsWith("VA_"));
        }
        assertEquals(CircuitBreaker.State.CLOSED, vendorACb.getState(), "5 次半开探测全部成功后应自动自愈回切 CLOSED");
        assertEquals(15, vendorAHits.get());
    }

    @Test
    void shouldTripOnSlowCallsAndFailoverSubsequentTrafficToVendorB() {
        CircuitBreaker vendorACb = circuitBreakerRegistry.circuitBreaker(SmsVendorGateway.VENDOR_A_CIRCUIT_BREAKER);

        // 注入慢响应（160ms > 测试阈值 120ms）：前 10 条在 VENDOR_A 慢成功并触发 slowCallRate=100% -> OPEN
        vendorADelayMs.set(160);
        for (int i = 1; i <= 10; i++) {
            ChannelSendResult result = smsVendorGateway.send("MSG_SLOW_" + i, "13800138000", "慢调用探测");
            assertEquals(VendorClient.VENDOR_A_CODE, result.vendorCode());
        }
        assertEquals(CircuitBreaker.State.OPEN, vendorACb.getState());
        assertEquals(100.0f, vendorACb.getMetrics().getSlowCallRate());
        assertEquals(0, vendorBHits.get());

        // 熔断后第 11 条毫秒级直切 VENDOR_B，不再等待 VENDOR_A 慢响应
        long startNanos = System.nanoTime();
        ChannelSendResult fallback = smsVendorGateway.send("MSG_SLOW_11", "13800138000", "熔断快切");
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        assertEquals(VendorClient.VENDOR_B_CODE, fallback.vendorCode());
        assertTrue(fallback.vendorMsgId().startsWith("VB_"));
        assertEquals(10, vendorAHits.get());
        assertEquals(1, vendorBHits.get());
        assertTrue(elapsedMs < 100, "OPEN 切流应跳过慢主通道毫秒级返回，实际耗时=" + elapsedMs + "ms");
    }

    @Test
    void shouldNotBlindFailoverOnVendorATimeoutAndShouldReconcileVendorBTimeoutAgainstVendorB() {
        CircuitBreaker vendorACb = circuitBreakerRegistry.circuitBreaker(SmsVendorGateway.VENDOR_A_CIRCUIT_BREAKER);

        // 1. VENDOR_A 返回 504（结果未知 5003）：熔断器计入 1 次失败，但绝不盲切 VENDOR_B，流水落 45 + VENDOR_A
        vendorAStatus.set(504);
        insertAcceptedRecord("MSG_TIMEOUT_A");
        consumerSendBridge.dispatch(smsTask("MSG_TIMEOUT_A"), 0, 2, "高优短信");

        assertEquals(1, vendorAHits.get());
        assertEquals(0, vendorBHits.get(), "主通道结果未知(5003)禁止盲切 VENDOR_B 防双发");
        assertEquals(1, vendorACb.getMetrics().getNumberOfFailedCalls(), "主通道超时仍须计入熔断器失败数");
        MsgRecord recordA = msgRecordMapper.selectByMessageId("MSG_TIMEOUT_A");
        assertEquals(MsgStatus.UNKNOWN, recordA.getStatus());
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), recordA.getErrorCode());
        assertEquals(VendorClient.VENDOR_A_CODE, recordA.getVendorCode());

        // 2. VENDOR_A 处于 OPEN 时切流至 VENDOR_B，若 VENDOR_B 也发生 504（结果未知 5003）：
        //    流水落 45 且精确记录 vendor_code=VENDOR_B，主动对账时查 VENDOR_B 收敛为 30
        vendorACb.transitionToOpenState();
        vendorBStatus.set(504);
        insertAcceptedRecord("MSG_TIMEOUT_B");
        consumerSendBridge.dispatch(smsTask("MSG_TIMEOUT_B"), 0, 2, "高优短信");

        MsgRecord recordB = msgRecordMapper.selectByMessageId("MSG_TIMEOUT_B");
        assertEquals(MsgStatus.UNKNOWN, recordB.getStatus());
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), recordB.getErrorCode());
        assertEquals(VendorClient.VENDOR_B_CODE, recordB.getVendorCode(),
                "备通道超时必须写入 VENDOR_B，防止对账误查 VENDOR_A");

        // 将 MSG_TIMEOUT_B 的下次查单时间提前至过去，验证 DeliveryReconciler 精确反查 VENDOR_B 收敛为 30
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .eq(MsgRecord::getMessageId, "MSG_TIMEOUT_B")
                .set(MsgRecord::getNextQueryTime, LocalDateTime.now().minusSeconds(5)));

        assertEquals(1, deliveryReconciler.reconcileUnknown());
        assertEquals(0, vendorAQueryHits.get(), "不应误查 VENDOR_A");
        assertEquals(1, vendorBQueryHits.get(), "应精确反查 VENDOR_B");

        MsgRecord convergedB = msgRecordMapper.selectByMessageId("MSG_TIMEOUT_B");
        assertEquals(MsgStatus.DELIVERED, convergedB.getStatus());
        assertEquals(VendorClient.VENDOR_B_CODE, convergedB.getVendorCode());
        assertEquals("VB_RECON_MSG_TIMEOUT_B", convergedB.getVendorMsgId());
    }

    private void dispatchSingleSms(String messageId) {
        insertAcceptedRecord(messageId);
        assertTrue(dispatchExecutor.sendAndUpdate(smsTask(messageId)));
    }

    private void insertAcceptedRecord(String messageId) {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId(messageId)
                .bizId("BIZ_" + messageId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("您的验证码是 123456")
                .status(MsgStatus.ACCEPTED)
                .build());
    }

    private MessageDispatchTask smsTask(String messageId) {
        return MessageDispatchTask.builder()
                .messageId(messageId)
                .bizId("BIZ_" + messageId)
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("您的验证码是 123456")
                .build();
    }

    private static void writeJson(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static String lastPathSegment(String path) {
        int idx = path.lastIndexOf('/');
        return idx >= 0 ? path.substring(idx + 1) : path;
    }

    private static void sleepQuietly(long delayMs) {
        if (delayMs <= 0) {
            return;
        }
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
