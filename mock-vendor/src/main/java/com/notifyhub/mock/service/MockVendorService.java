package com.notifyhub.mock.service;

import com.notifyhub.mock.common.MockVendorException;
import com.notifyhub.mock.common.ProbabilityHelper;
import com.notifyhub.mock.config.MockVendorProperties;
import com.notifyhub.mock.model.DeliveryStatus;
import com.notifyhub.mock.model.IdempotencyStatus;
import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.VendorConfigSnapshot;
import com.notifyhub.mock.model.VendorRuntimeState;
import com.notifyhub.mock.model.dto.MockCallbackReplayAttemptResp;
import com.notifyhub.mock.model.dto.MockCallbackReplayReq;
import com.notifyhub.mock.model.dto.MockCallbackReplayResp;
import com.notifyhub.mock.model.dto.MockCallbackReq;
import com.notifyhub.mock.model.dto.MockConfigReq;
import com.notifyhub.mock.model.dto.MockConfigResp;
import com.notifyhub.mock.model.dto.MockQueryResp;
import com.notifyhub.mock.model.dto.MockSendReq;
import com.notifyhub.mock.model.dto.MockSendResp;
import com.notifyhub.mock.model.dto.VendorStatusResp;
import com.notifyhub.mock.model.entity.VendorIdempotency;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * 模拟外部短信供应商核心处理服务。
 */
@Slf4j
@Service
public class MockVendorService {

    static final int REPLAY_STATUS_VENDOR_ACCEPTED = 20;
    static final int REPLAY_STATUS_DELIVERED = 30;
    static final int REPLAY_STATUS_FAILED = 40;
    static final int MAX_REPLAY_COUNT = 100;
    static final long MAX_REPLAY_INTERVAL_MS = 10_000L;
    static final String DEFAULT_REPLAY_FAIL_REASON = "模拟重放投递失败: 干扰回调";

    private final Map<MockVendorType, VendorRuntimeState> vendorStates;
    private final MockCallbackDispatcher callbackDispatcher;
    private final VendorIdempotencyStore idempotencyStore;
    private final MockVendorProperties properties;
    private final DoubleSupplier randomSupplier;

    @Autowired
    public MockVendorService(MockVendorProperties properties,
                             MockCallbackDispatcher callbackDispatcher,
                             VendorIdempotencyStore idempotencyStore) {
        this(properties, callbackDispatcher, idempotencyStore, () -> ThreadLocalRandom.current().nextDouble());
    }

    MockVendorService(MockVendorProperties properties,
                      MockCallbackDispatcher callbackDispatcher,
                      VendorIdempotencyStore idempotencyStore,
                      DoubleSupplier randomSupplier) {
        this.vendorStates = new EnumMap<>(MockVendorType.class);
        for (MockVendorType vendorType : MockVendorType.values()) {
            this.vendorStates.put(vendorType,
                    new VendorRuntimeState(vendorType, properties.toInitialSnapshot(vendorType)));
        }
        this.callbackDispatcher = callbackDispatcher;
        this.idempotencyStore = idempotencyStore;
        this.properties = properties;
        this.randomSupplier = randomSupplier;
    }

    /**
     * 模拟外部供应商受理短信请求。
     *
     * <p>先按 {@code vendorCode + messageId} 抢占业务幂等键，只有抢占成功者才会真正执行
     * 延迟注入、故障注入、流水号生成与异步回执；重复请求直接复用已有流水号，
     * 因此 RocketMQ 的重复投递与人工补发都不会让用户收到两条短信。</p>
     */
    public MockSendResp send(MockVendorType vendorType, MockSendReq req) {
        VendorRuntimeState state = getState(vendorType);
        state.incrementTotalRequests();

        String messageId = trimToNull(req != null ? req.getMessageId() : null);
        if (!properties.getIdempotency().isEnabled() || messageId == null) {
            return doSend(vendorType, state, req);
        }

        String receiver = req.getReceiver();
        String contentHash = VendorIdempotencyStore.contentHashOf(req.getContent());
        VendorIdempotencyStore.ClaimResult claim =
                idempotencyStore.tryClaim(vendorType, messageId, receiver, contentHash);

        if (claim instanceof VendorIdempotencyStore.ClaimResult.Duplicate duplicate) {
            state.incrementDuplicateSuppressedCount();
            log.info("判定为重复请求并跳过发送: vendor={}, messageId={}, vendorMsgId={}",
                    vendorType.getCode(), messageId, duplicate.vendorMsgId());
            return new MockSendResp(duplicate.vendorMsgId());
        }

        VendorConfigSnapshot config = state.getConfig();
        String vendorMsgId;
        try {
            vendorMsgId = acceptRequest(vendorType, state, config);
        } catch (RuntimeException ex) {
            idempotencyStore.release(vendorType, messageId);
            throw ex;
        }

        // 先落盘 SUCCEEDED 再调度异步回调，消除 callbackDelay=0 时写投递结果竞态，且受理后不再释放幂等锁
        try {
            idempotencyStore.markSucceeded(vendorType, messageId, vendorMsgId);
        } catch (RuntimeException ex) {
            log.error("[ALERT] 供应商已受理但回写幂等记录失败，保留 IN_FLIGHT 不释放防重复发送: "
                            + "vendor={}, messageId={}, vendorMsgId={}, error={}",
                    vendorType.getCode(), messageId, vendorMsgId, ex.getMessage(), ex);
        }
        callbackDispatcher.scheduleCallback(state, messageId, vendorMsgId, config);
        return new MockSendResp(vendorMsgId);
    }

    /**
     * 无幂等模式下执行一次真实的供应商受理流程：延迟注入、故障注入、生成流水号并调度异步回执。
     */
    private MockSendResp doSend(MockVendorType vendorType, VendorRuntimeState state, MockSendReq req) {
        VendorConfigSnapshot config = state.getConfig();
        String vendorMsgId = acceptRequest(vendorType, state, config);
        String messageId = trimToNull(req != null ? req.getMessageId() : null);
        callbackDispatcher.scheduleCallback(state, messageId, vendorMsgId, config);
        return new MockSendResp(vendorMsgId);
    }

    private String acceptRequest(MockVendorType vendorType, VendorRuntimeState state, VendorConfigSnapshot config) {
        simulateDelay(vendorType, state, config.delayMs());

        if (ProbabilityHelper.shouldTrigger(config.failRate(), randomSupplier)) {
            state.incrementFailedCount();
            throw new MockVendorException(vendorType,
                    String.format("%s模拟通道故障(failRate=%.2f)", vendorType.getCode(), config.failRate()));
        }

        state.incrementAcceptedCount();
        return generateVendorMsgId(vendorType);
    }

    /**
     * 按供应商编码与中台 messageId 查询投递状态，供 notify-core 错过异步回调时主动对账。
     */
    public MockQueryResp queryStatus(MockVendorType vendorType, String messageId) {
        String normalizedId = trimToNull(messageId);
        if (normalizedId == null) {
            throw new IllegalArgumentException("messageId不能为空");
        }
        VendorIdempotency record = idempotencyStore.findByKey(vendorType, normalizedId);
        if (record == null) {
            return MockQueryResp.builder()
                    .vendorCode(vendorType.getCode())
                    .messageId(normalizedId)
                    .deliveryStatus(DeliveryStatus.CODE_NOT_FOUND)
                    .build();
        }
        if (record.getStatus() == null || record.getStatus() == IdempotencyStatus.IN_FLIGHT) {
            return MockQueryResp.builder()
                    .vendorCode(vendorType.getCode())
                    .messageId(normalizedId)
                    .vendorMsgId(record.getVendorMsgId())
                    .deliveryStatus(DeliveryStatus.CODE_PENDING)
                    .build();
        }
        return MockQueryResp.builder()
                .vendorCode(vendorType.getCode())
                .messageId(normalizedId)
                .vendorMsgId(record.getVendorMsgId())
                .deliveryStatus(DeliveryStatus.toCode(record.getDeliveryStatus()))
                .failReason(record.getFailReason())
                .build();
    }

    /**
     * 动态修改指定供应商配置（未传字段保持原值），并返回所有供应商最新配置与累计统计计数。
     */
    public MockConfigResp updateOrGetConfig(MockConfigReq req) {
        String updatedVendor = applyConfigUpdateIfPresent(req);
        Map<String, VendorStatusResp> vendors = new LinkedHashMap<>();
        for (MockVendorType vendorType : MockVendorType.values()) {
            VendorRuntimeState state = getState(vendorType);
            vendors.put(vendorType.getCode(),
                    new VendorStatusResp(vendorType.getCode(), state.getConfig(), state.snapshotStats()));
        }
        return new MockConfigResp(updatedVendor, vendors);
    }

    /**
     * 手动连续或并发向 notify-core 重放短信回执（支持 30 已送达、40 终态失败及 20 通道已受理逆序干扰）。
     */
    public MockCallbackReplayResp replayCallbacks(MockCallbackReplayReq req) {
        if (req == null) {
            throw new IllegalArgumentException("重放请求参数不能为空");
        }
        String messageId = trimToNull(req.getMessageId());
        String vendorMsgId = trimToNull(req.getVendorMsgId());
        if (messageId == null && vendorMsgId == null) {
            throw new IllegalArgumentException("messageId和vendorMsgId不能同时为空");
        }

        MockVendorType vendorType = resolveReplayVendorType(req.getVendorCode(), vendorMsgId);
        List<Integer> statuses = validateReplayStatuses(req.getStatuses());
        int count = resolveReplayCount(req.getCount(), statuses);
        boolean concurrent = Boolean.TRUE.equals(req.getConcurrent());
        long intervalMs = resolveReplayIntervalMs(req.getIntervalMs(), concurrent);
        String failReason = trimToNull(req.getFailReason());
        if (failReason == null) {
            failReason = DEFAULT_REPLAY_FAIL_REASON;
        }

        List<MockCallbackReq> payloads = buildReplayPayloads(
                vendorType, messageId, vendorMsgId, count, req.getDelivered(), statuses, failReason);
        List<MockCallbackReplayAttemptResp> attempts =
                callbackDispatcher.replayCallbacks(payloads, concurrent, intervalMs);

        int successCount = (int) attempts.stream()
                .filter(MockCallbackReplayAttemptResp::httpSuccess)
                .count();
        int failedCount = attempts.size() - successCount;

        log.info("手动回执重放完成: vendor={}, messageId={}, vendorMsgId={}, concurrent={}, requested={}, success={}, failed={}",
                vendorType.getCode(), messageId, vendorMsgId, concurrent, count, successCount, failedCount);

        return MockCallbackReplayResp.builder()
                .vendorCode(vendorType.getCode())
                .messageId(messageId)
                .vendorMsgId(vendorMsgId)
                .callbackUrl(callbackDispatcher.getCallbackUrl())
                .concurrent(concurrent)
                .requestedCount(count)
                .successCount(successCount)
                .failedCount(failedCount)
                .attempts(attempts)
                .build();
    }

    /**
     * 清空全部幂等记录，返回被清除的行数。
     */
    public int resetIdempotency() {
        int cleared = idempotencyStore.resetAll();
        log.info("已清空供应商侧幂等记录: cleared={}", cleared);
        return cleared;
    }

    /**
     * 获取指定供应商的运行时状态（含配置快照与统计计数）。
     */
    public VendorRuntimeState getState(MockVendorType vendorType) {
        VendorRuntimeState state = vendorStates.get(vendorType);
        if (state == null) {
            throw new IllegalArgumentException("不支持的模拟供应商类型: " + vendorType);
        }
        return state;
    }

    private void simulateDelay(MockVendorType vendorType, VendorRuntimeState state, long delayMs) {
        if (delayMs <= 0) {
            return;
        }
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            state.incrementFailedCount();
            throw new MockVendorException(vendorType, vendorType.getCode() + "模拟延迟等待被中断");
        }
    }

    private String generateVendorMsgId(MockVendorType vendorType) {
        return vendorType.getMsgIdPrefix() + UUID.randomUUID().toString().replace("-", "");
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private String applyConfigUpdateIfPresent(MockConfigReq req) {
        if (req == null) {
            return null;
        }
        boolean hasVendorCode = StringUtils.hasText(req.getVendorCode());
        boolean hasUpdates = req.hasConfigUpdates();
        if (!hasVendorCode) {
            if (hasUpdates) {
                throw new IllegalArgumentException("修改配置时必须指定vendorCode (VENDOR_A 或 VENDOR_B)");
            }
            return null;
        }

        MockVendorType vendorType = MockVendorType.fromCode(req.getVendorCode());
        if (!hasUpdates) {
            return null;
        }

        VendorRuntimeState state = getState(vendorType);
        VendorConfigSnapshot updated = state.updateConfig(current -> mergeConfig(current, req));
        log.info("更新模拟供应商配置: vendor={}, config={}", vendorType.getCode(), updated);
        return vendorType.getCode();
    }

    private MockVendorType resolveReplayVendorType(String vendorCode, String vendorMsgId) {
        if (StringUtils.hasText(vendorCode)) {
            return MockVendorType.fromCode(vendorCode);
        }
        if (vendorMsgId != null) {
            String upper = vendorMsgId.toUpperCase(Locale.ROOT);
            for (MockVendorType type : MockVendorType.values()) {
                if (upper.startsWith(type.getMsgIdPrefix())) {
                    return type;
                }
            }
        }
        return MockVendorType.VENDOR_A;
    }

    private List<Integer> validateReplayStatuses(List<Integer> statuses) {
        if (statuses == null) {
            return null;
        }
        if (statuses.isEmpty()) {
            throw new IllegalArgumentException("statuses不能为空列表");
        }
        for (Integer status : statuses) {
            if (status == null
                    || (status != REPLAY_STATUS_VENDOR_ACCEPTED
                    && status != REPLAY_STATUS_DELIVERED
                    && status != REPLAY_STATUS_FAILED)) {
                throw new IllegalArgumentException(
                        "statuses仅支持 20(通道已受理干扰)、30(已送达) 或 40(终态失败)，非法值: " + status);
            }
        }
        return statuses;
    }

    private int resolveReplayCount(Integer requestedCount, List<Integer> statuses) {
        int resolved = requestedCount != null
                ? requestedCount
                : (statuses != null ? statuses.size() : 1);
        if (resolved < 1 || resolved > MAX_REPLAY_COUNT) {
            throw new IllegalArgumentException("count必须在1到" + MAX_REPLAY_COUNT + "之间");
        }
        return resolved;
    }

    private long resolveReplayIntervalMs(Long requestedIntervalMs, boolean concurrent) {
        long resolved = requestedIntervalMs != null ? requestedIntervalMs : 0L;
        if (resolved < 0L || resolved > MAX_REPLAY_INTERVAL_MS) {
            throw new IllegalArgumentException("intervalMs必须在0到" + MAX_REPLAY_INTERVAL_MS + "之间");
        }
        if (concurrent && resolved > 0L) {
            throw new IllegalArgumentException("并发重放模式不支持设置intervalMs");
        }
        return resolved;
    }

    private List<MockCallbackReq> buildReplayPayloads(MockVendorType vendorType,
                                                      String messageId,
                                                      String vendorMsgId,
                                                      int count,
                                                      Boolean delivered,
                                                      List<Integer> statuses,
                                                      String failReason) {
        int singleStatus = Boolean.FALSE.equals(delivered) ? REPLAY_STATUS_FAILED : REPLAY_STATUS_DELIVERED;
        List<MockCallbackReq> payloads = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int targetStatus = statuses != null ? statuses.get(i % statuses.size()) : singleStatus;
            boolean isDelivered = targetStatus == REPLAY_STATUS_DELIVERED;
            String attemptFailReason = targetStatus == REPLAY_STATUS_FAILED ? failReason : null;
            payloads.add(MockCallbackReq.builder()
                    .vendorCode(vendorType.getCode())
                    .messageId(messageId)
                    .vendorMsgId(vendorMsgId)
                    .delivered(isDelivered)
                    .failReason(attemptFailReason)
                    .status(targetStatus)
                    .build());
        }
        return payloads;
    }

    private VendorConfigSnapshot mergeConfig(VendorConfigSnapshot current, MockConfigReq req) {
        return new VendorConfigSnapshot(
                req.getDelayMs() != null ? req.getDelayMs() : current.delayMs(),
                req.getFailRate() != null ? req.getFailRate() : current.failRate(),
                req.getCallbackDelayMs() != null ? req.getCallbackDelayMs() : current.callbackDelayMs(),
                req.getCallbackFailRate() != null ? req.getCallbackFailRate() : current.callbackFailRate()
        );
    }
}
