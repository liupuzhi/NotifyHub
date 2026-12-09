package com.notifyhub.mock.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.mock.common.MockIdempotencyConflictException;
import com.notifyhub.mock.common.MockVendorException;
import com.notifyhub.mock.config.MockVendorProperties;
import com.notifyhub.mock.mapper.VendorIdempotencyMapper;
import com.notifyhub.mock.model.DeliveryStatus;
import com.notifyhub.mock.model.IdempotencyStatus;
import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.entity.VendorIdempotency;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

/**
 * 供应商侧业务幂等控制。
 *
 * <p>并发正确性完全由唯一索引 {@code uk_vendor_message(vendor_code, message_id)} 提供：
 * 同一幂等键只有一次 {@code INSERT} 能成功，成功者（下称「赢家」）才获得调用渠道的权限。
 * 其余请求读到已有记录后复用同一外部流水号，不会再触发一次真实发送与回执。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VendorIdempotencyStore {

    private final VendorIdempotencyMapper mapper;
    private final MockVendorProperties properties;

    /**
     * 抢占结果：要么获得发送权，要么判定为重复请求并携带可复用的流水号。
     */
    public sealed interface ClaimResult permits ClaimResult.Granted, ClaimResult.Duplicate {

        record Granted() implements ClaimResult {
        }

        record Duplicate(String vendorMsgId) implements ClaimResult {
        }
    }

    /**
     * 尝试抢占幂等键。抢占成功返回 {@link ClaimResult.Granted}，否则返回可复用的流水号。
     */
    public ClaimResult tryClaim(MockVendorType vendorType, String messageId, String receiver, String contentHash) {
        String vendorCode = vendorType.getCode();
        if (insertInFlight(vendorCode, messageId, receiver, contentHash)) {
            return new ClaimResult.Granted();
        }

        VendorIdempotency existing = mapper.selectByKey(vendorCode, messageId);
        if (existing == null) {
            // 赢家刚失败释放了记录，补一次抢占
            if (insertInFlight(vendorCode, messageId, receiver, contentHash)) {
                return new ClaimResult.Granted();
            }
            existing = mapper.selectByKey(vendorCode, messageId);
            if (existing == null) {
                throw new MockVendorException(vendorType, "幂等键抢占失败: " + messageId);
            }
        }

        verifyFingerprint(vendorType, messageId, existing, receiver, contentHash);

        if (existing.getStatus() != null && existing.getStatus() == IdempotencyStatus.SUCCEEDED) {
            log.info("命中幂等键，复用已有流水号: vendor={}, messageId={}, vendorMsgId={}",
                    vendorCode, messageId, existing.getVendorMsgId());
            return new ClaimResult.Duplicate(existing.getVendorMsgId());
        }

        return awaitInFlight(vendorType, messageId, receiver, contentHash);
    }

    /**
     * 发送成功后回填外部流水号。
     */
    public void markSucceeded(MockVendorType vendorType, String messageId, String vendorMsgId) {
        int affected = mapper.markSucceeded(vendorType.getCode(), messageId, vendorMsgId);
        if (affected == 0) {
            log.warn("回填幂等记录未生效（记录可能已被清理）: vendor={}, messageId={}, vendorMsgId={}",
                    vendorType.getCode(), messageId, vendorMsgId);
        }
    }

    /**
     * 持久化最终投递结果（已送达 / 失败），确保中台错过异步回调后仍可通过主动查单收敛。
     */
    public void recordDeliveryResult(MockVendorType vendorType,
                                     String messageId,
                                     boolean delivered,
                                     String failReason) {
        if (messageId == null || !properties.getIdempotency().isEnabled()) {
            return;
        }
        int targetStatus = delivered ? DeliveryStatus.DELIVERED : DeliveryStatus.FAILED;
        String storedReason = delivered ? null : failReason;
        int affected = mapper.markDeliveryResult(vendorType.getCode(), messageId, targetStatus, storedReason);
        if (affected == 0) {
            log.debug("记录投递结果未生效（可能已记录或记录不存在）: vendor={}, messageId={}, delivered={}",
                    vendorType.getCode(), messageId, delivered);
        }
    }

    /**
     * 按供应商编码与 messageId 查询持久化记录，供主动查单接口使用。
     */
    public VendorIdempotency findByKey(MockVendorType vendorType, String messageId) {
        return mapper.selectByKey(vendorType.getCode(), messageId);
    }

    /**
     * 发送失败时释放抢占，使同一幂等键的重试能够重新拿到发送权。
     */
    public void release(MockVendorType vendorType, String messageId) {
        mapper.release(vendorType.getCode(), messageId);
    }

    /**
     * 清空全部幂等记录，供压测场景在运行前重置状态。
     */
    public int resetAll() {
        return mapper.delete(Wrappers.<VendorIdempotency>lambdaQuery());
    }

    /**
     * 定时清理过期记录：崩溃遗留的「发送中」与超出保鲜期的「已受理」。
     */
    @Scheduled(fixedDelayString = "${mock.idempotency.cleanup-interval-ms:60000}")
    public void evictExpired() {
        MockVendorProperties.IdempotencyProperties cfg = properties.getIdempotency();
        if (!cfg.isEnabled()) {
            return;
        }
        LocalDateTime staleBefore = LocalDateTime.now().minusNanos(cfg.getStaleInFlightMs() * 1_000_000L);
        LocalDateTime expireBefore = LocalDateTime.now().minusNanos(cfg.getExpireAfterMs() * 1_000_000L);

        int stale = mapper.delete(Wrappers.<VendorIdempotency>lambdaQuery()
                .eq(VendorIdempotency::getStatus, IdempotencyStatus.IN_FLIGHT)
                .lt(VendorIdempotency::getUpdateTime, staleBefore));
        int expired = mapper.delete(Wrappers.<VendorIdempotency>lambdaQuery()
                .eq(VendorIdempotency::getStatus, IdempotencyStatus.SUCCEEDED)
                .lt(VendorIdempotency::getUpdateTime, expireBefore));
        if (stale > 0 || expired > 0) {
            log.info("清理过期幂等记录: 崩溃遗留={}, 超出保鲜期={}", stale, expired);
        }
    }

    /**
     * 插入「发送中」记录，唯一索引冲突时返回 false 表示已被其它请求抢占。
     *
     * <p>此方法必须在独立短事务内提交，不能与真实的渠道调用包在同一事务里，
     * 否则延迟注入会长时间持有行锁与连接。</p>
     */
    private boolean insertInFlight(String vendorCode, String messageId, String receiver, String contentHash) {
        VendorIdempotency record = VendorIdempotency.builder()
                .vendorCode(vendorCode)
                .messageId(messageId)
                .receiver(receiver)
                .contentHash(contentHash)
                .status(IdempotencyStatus.IN_FLIGHT)
                .deliveryStatus(DeliveryStatus.PENDING)
                .build();
        try {
            mapper.insert(record);
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    /**
     * 等待在途发送完成；若在途记录已超期，视为抢占者崩溃并接管。
     */
    private ClaimResult awaitInFlight(MockVendorType vendorType,
                                      String messageId,
                                      String receiver,
                                      String contentHash) {
        MockVendorProperties.IdempotencyProperties cfg = properties.getIdempotency();
        String vendorCode = vendorType.getCode();
        long deadline = System.currentTimeMillis() + cfg.getWaitTimeoutMs();

        while (System.currentTimeMillis() < deadline) {
            VendorIdempotency current = mapper.selectByKey(vendorCode, messageId);
            if (current == null) {
                if (insertInFlight(vendorCode, messageId, receiver, contentHash)) {
                    return new ClaimResult.Granted();
                }
                current = mapper.selectByKey(vendorCode, messageId);
                if (current == null) {
                    continue;
                }
            }
            if (current.getStatus() != null && current.getStatus() == IdempotencyStatus.SUCCEEDED) {
                log.info("等待结束后复用流水号: vendor={}, messageId={}, vendorMsgId={}",
                        vendorCode, messageId, current.getVendorMsgId());
                return new ClaimResult.Duplicate(current.getVendorMsgId());
            }
            if (isStale(current, cfg.getStaleInFlightMs())) {
                log.warn("[ALERT] 检测到超期的发送中记录，接管处理: vendor={}, messageId={}, updateTime={}",
                        vendorCode, messageId, current.getUpdateTime());
                mapper.release(vendorCode, messageId);
                if (insertInFlight(vendorCode, messageId, receiver, contentHash)) {
                    return new ClaimResult.Granted();
                }
            }
            sleepQuietly(cfg.getPollIntervalMs());
        }

        throw new MockIdempotencyConflictException(vendorType, messageId,
                "同一 messageId 的发送仍在进行中，请稍后重试: " + messageId);
    }

    private boolean isStale(VendorIdempotency record, long staleInFlightMs) {
        LocalDateTime updateTime = record.getUpdateTime();
        if (updateTime == null) {
            return false;
        }
        return updateTime.isBefore(LocalDateTime.now().minusNanos(staleInFlightMs * 1_000_000L));
    }

    private void verifyFingerprint(MockVendorType vendorType,
                                   String messageId,
                                   VendorIdempotency existing,
                                   String receiver,
                                   String contentHash) {
        boolean sameReceiver = equalsNullSafe(existing.getReceiver(), receiver);
        boolean sameContent = equalsNullSafe(existing.getContentHash(), contentHash);
        if (sameReceiver && sameContent) {
            return;
        }
        log.error("[ALERT] 同一幂等键被不同内容复用: vendor={}, messageId={}, receiver变更={}, content变更={}",
                vendorType.getCode(), messageId, !sameReceiver, !sameContent);
        throw new MockIdempotencyConflictException(vendorType, messageId,
                "同一 messageId 携带了不同的接收人或文案，拒绝复用已有流水号: " + messageId);
    }

    private boolean equalsNullSafe(String left, String right) {
        return left == null ? right == null : left.equals(right);
    }

    private void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 计算文案指纹，用于识别同一 messageId 下的内容变更。
     */
    public static String contentHashOf(String content) {
        String normalized = content == null ? "" : content;
        return DigestUtils.md5DigestAsHex(normalized.getBytes(StandardCharsets.UTF_8));
    }
}
