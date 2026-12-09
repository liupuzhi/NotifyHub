package com.notifyhub.mock.service;

import com.notifyhub.mock.config.MockVendorProperties;
import com.notifyhub.mock.mapper.VendorIdempotencyMapper;
import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.entity.VendorIdempotency;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 供应商侧业务幂等验收：在真实数据库上验证唯一索引 {@code uk_vendor_message} 的原子抢占语义。
 *
 * <p>mock 无法体现唯一索引的并发冲突，因此直接连库用并发线程验证「只有一个赢家」。</p>
 *
 * <p>注意：本类不使用 {@code @Transactional}。测试事务在未提交前对其它线程不可见，
 * 并发抢占必须在不同连接上竞争同一行才有意义，改由每个用例自行清理数据。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
class VendorIdempotencyStoreTest {

    private static final String PREFIX = "MSG_STORE_";

    @Autowired
    private VendorIdempotencyStore store;

    @Autowired
    private VendorIdempotencyMapper mapper;

    @Autowired
    private MockVendorProperties properties;

    @BeforeEach
    void setUp() {
        cleanUp();
    }

    @AfterEach
    void tearDown() {
        cleanUp();
    }

    private void cleanUp() {
        mapper.delete(com.baomidou.mybatisplus.core.toolkit.Wrappers.<VendorIdempotency>lambdaQuery()
                .likeRight(VendorIdempotency::getMessageId, PREFIX));
    }

    private String hash(String content) {
        return VendorIdempotencyStore.contentHashOf(content);
    }

    @Test
    void firstClaimShouldGrantAndSecondShouldReuseVendorMsgId() {
        String messageId = PREFIX + "SERIAL";

        VendorIdempotencyStore.ClaimResult first =
                store.tryClaim(MockVendorType.VENDOR_A, messageId, "13800138000", hash("文案"));
        assertTrue(first instanceof VendorIdempotencyStore.ClaimResult.Granted);

        store.markSucceeded(MockVendorType.VENDOR_A, messageId, "VA_SERIAL");

        VendorIdempotencyStore.ClaimResult second =
                store.tryClaim(MockVendorType.VENDOR_A, messageId, "13800138000", hash("文案"));
        assertTrue(second instanceof VendorIdempotencyStore.ClaimResult.Duplicate);
        assertEquals("VA_SERIAL", ((VendorIdempotencyStore.ClaimResult.Duplicate) second).vendorMsgId());
    }

    @Test
    void concurrentClaimsShouldProduceExactlyOneWinner() throws Exception {
        String messageId = PREFIX + "CONCURRENT";
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger winners = new AtomicInteger();
        Set<String> vendorMsgIds = java.util.Collections.synchronizedSet(new HashSet<>());

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    VendorIdempotencyStore.ClaimResult result =
                            store.tryClaim(MockVendorType.VENDOR_A, messageId, "13800138000", hash("并发文案"));
                    if (result instanceof VendorIdempotencyStore.ClaimResult.Granted) {
                        winners.incrementAndGet();
                        store.markSucceeded(MockVendorType.VENDOR_A, messageId, "VA_CONCURRENT");
                        vendorMsgIds.add("VA_CONCURRENT");
                    } else {
                        vendorMsgIds.add(((VendorIdempotencyStore.ClaimResult.Duplicate) result).vendorMsgId());
                    }
                } catch (Exception ignored) {
                    // 并发等待超时等瞬时异常不影响「唯一赢家」断言
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS), "并发任务未在预期时间内完成");
        pool.shutdownNow();

        assertEquals(1, winners.get(), "唯一索引只允许一个赢家");
        assertEquals(Set.of("VA_CONCURRENT"), vendorMsgIds, "所有请求都应拿到同一流水号");
        assertEquals(1, countRows(messageId));
    }

    @Test
    void differentFingerprintShouldBeRejectedAsConflict() {
        String messageId = PREFIX + "CONFLICT";
        store.tryClaim(MockVendorType.VENDOR_A, messageId, "13800138000", hash("原始文案"));
        store.markSucceeded(MockVendorType.VENDOR_A, messageId, "VA_CONFLICT");

        assertThrows(com.notifyhub.mock.common.MockIdempotencyConflictException.class,
                () -> store.tryClaim(MockVendorType.VENDOR_A, messageId, "13800138000", hash("被篡改的文案")));
        assertThrows(com.notifyhub.mock.common.MockIdempotencyConflictException.class,
                () -> store.tryClaim(MockVendorType.VENDOR_A, messageId, "13900139000", hash("原始文案")));
    }

    @Test
    void releaseShouldAllowReclaim() {
        String messageId = PREFIX + "RELEASE";
        assertTrue(store.tryClaim(MockVendorType.VENDOR_A, messageId, "13800138000", hash("文案"))
                instanceof VendorIdempotencyStore.ClaimResult.Granted);

        store.release(MockVendorType.VENDOR_A, messageId);

        assertEquals(0, countRows(messageId));
        assertTrue(store.tryClaim(MockVendorType.VENDOR_A, messageId, "13800138000", hash("文案"))
                instanceof VendorIdempotencyStore.ClaimResult.Granted);
    }

    @Test
    void releaseShouldNotRemoveSucceededRecord() {
        String messageId = PREFIX + "KEEP";
        store.tryClaim(MockVendorType.VENDOR_A, messageId, "13800138000", hash("文案"));
        store.markSucceeded(MockVendorType.VENDOR_A, messageId, "VA_KEEP");

        store.release(MockVendorType.VENDOR_A, messageId);

        VendorIdempotency row = mapper.selectByKey(MockVendorType.VENDOR_A.getCode(), messageId);
        assertNotNull(row, "已受理记录不得被失败释放误删");
        assertEquals("VA_KEEP", row.getVendorMsgId());
    }

    @Test
    void staleInFlightRecordShouldBeTakenOver() {
        String messageId = PREFIX + "STALE";
        VendorIdempotency stale = VendorIdempotency.builder()
                .vendorCode(MockVendorType.VENDOR_A.getCode())
                .messageId(messageId)
                .receiver("13800138000")
                .contentHash(hash("文案"))
                .status(com.notifyhub.mock.model.IdempotencyStatus.IN_FLIGHT)
                .build();
        mapper.insert(stale);
        // 直接把更新时间回拨到远超 stale 阈值之前，模拟抢占者崩溃
        mapper.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<VendorIdempotency>lambdaUpdate()
                .set(VendorIdempotency::getUpdateTime, java.time.LocalDateTime.now().minusDays(1))
                .eq(VendorIdempotency::getMessageId, messageId));

        VendorIdempotencyStore.ClaimResult result =
                store.tryClaim(MockVendorType.VENDOR_A, messageId, "13800138000", hash("文案"));

        assertTrue(result instanceof VendorIdempotencyStore.ClaimResult.Granted,
                "超期的发送中记录应被后续请求接管");
    }

    @Test
    void evictExpiredShouldRemoveStaleInFlightAndAgedSucceeded() {
        String staleId = PREFIX + "EVICT_STALE";
        String agedId = PREFIX + "EVICT_AGED";
        mapper.insert(VendorIdempotency.builder()
                .vendorCode(MockVendorType.VENDOR_A.getCode())
                .messageId(staleId)
                .receiver("13800138000")
                .contentHash(hash("文案"))
                .status(com.notifyhub.mock.model.IdempotencyStatus.IN_FLIGHT)
                .build());
        mapper.insert(VendorIdempotency.builder()
                .vendorCode(MockVendorType.VENDOR_A.getCode())
                .messageId(agedId)
                .receiver("13800138000")
                .contentHash(hash("文案"))
                .status(com.notifyhub.mock.model.IdempotencyStatus.SUCCEEDED)
                .vendorMsgId("VA_AGED")
                .build());
        mapper.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<VendorIdempotency>lambdaUpdate()
                .set(VendorIdempotency::getUpdateTime, java.time.LocalDateTime.now().minusDays(2))
                .in(VendorIdempotency::getMessageId, List.of(staleId, agedId)));

        store.evictExpired();

        assertEquals(0, countRows(staleId));
        assertEquals(0, countRows(agedId));
    }

    @Test
    void recordDeliveryResultShouldPersistAndProtectOneWayTransition() {
        String messageId = PREFIX + "DELIVERY_RESULT";
        store.tryClaim(MockVendorType.VENDOR_A, messageId, "13800138000", hash("投递结果持久化"));
        store.markSucceeded(MockVendorType.VENDOR_A, messageId, "VA_DR_1");

        VendorIdempotency initial = store.findByKey(MockVendorType.VENDOR_A, messageId);
        assertEquals(com.notifyhub.mock.model.DeliveryStatus.PENDING, initial.getDeliveryStatus());

        store.recordDeliveryResult(MockVendorType.VENDOR_A, messageId, true, null);
        VendorIdempotency delivered = store.findByKey(MockVendorType.VENDOR_A, messageId);
        assertEquals(com.notifyhub.mock.model.DeliveryStatus.DELIVERED, delivered.getDeliveryStatus());

        // 单向保护：已送达不得被后续失败覆盖
        store.recordDeliveryResult(MockVendorType.VENDOR_A, messageId, false, "晚到的失败");
        VendorIdempotency after = store.findByKey(MockVendorType.VENDOR_A, messageId);
        assertEquals(com.notifyhub.mock.model.DeliveryStatus.DELIVERED, after.getDeliveryStatus());
    }

    private long countRows(String messageId) {
        return mapper.selectCount(com.baomidou.mybatisplus.core.toolkit.Wrappers.<VendorIdempotency>lambdaQuery()
                .eq(VendorIdempotency::getMessageId, messageId));
    }
}
