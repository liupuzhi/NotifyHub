package com.notifyhub.mock.service;

import com.notifyhub.mock.common.MockVendorException;
import com.notifyhub.mock.common.ProbabilityHelper;
import com.notifyhub.mock.config.MockVendorProperties;
import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.VendorConfigSnapshot;
import com.notifyhub.mock.model.VendorRuntimeState;
import com.notifyhub.mock.model.dto.MockConfigReq;
import com.notifyhub.mock.model.dto.MockConfigResp;
import com.notifyhub.mock.model.dto.MockSendReq;
import com.notifyhub.mock.model.dto.MockSendResp;
import com.notifyhub.mock.model.dto.VendorStatusResp;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.EnumMap;
import java.util.LinkedHashMap;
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

    private final Map<MockVendorType, VendorRuntimeState> vendorStates;
    private final MockCallbackDispatcher callbackDispatcher;
    private final DoubleSupplier randomSupplier;

    @Autowired
    public MockVendorService(MockVendorProperties properties, MockCallbackDispatcher callbackDispatcher) {
        this(properties, callbackDispatcher, () -> ThreadLocalRandom.current().nextDouble());
    }

    MockVendorService(MockVendorProperties properties,
                      MockCallbackDispatcher callbackDispatcher,
                      DoubleSupplier randomSupplier) {
        this.vendorStates = new EnumMap<>(MockVendorType.class);
        for (MockVendorType vendorType : MockVendorType.values()) {
            this.vendorStates.put(vendorType,
                    new VendorRuntimeState(vendorType, properties.toInitialSnapshot(vendorType)));
        }
        this.callbackDispatcher = callbackDispatcher;
        this.randomSupplier = randomSupplier;
    }

    /**
     * 模拟外部供应商受理短信请求：执行延迟、故障注入并异步回调中台。
     */
    public MockSendResp send(MockVendorType vendorType, MockSendReq req) {
        VendorRuntimeState state = getState(vendorType);
        state.incrementTotalRequests();

        VendorConfigSnapshot config = state.getConfig();
        simulateDelay(vendorType, state, config.delayMs());

        if (ProbabilityHelper.shouldTrigger(config.failRate(), randomSupplier)) {
            state.incrementFailedCount();
            throw new MockVendorException(vendorType,
                    String.format("%s模拟通道故障(failRate=%.2f)", vendorType.getCode(), config.failRate()));
        }

        state.incrementAcceptedCount();
        String vendorMsgId = generateVendorMsgId(vendorType);
        String messageId = trimToNull(req != null ? req.getMessageId() : null);
        callbackDispatcher.scheduleCallback(state, messageId, vendorMsgId, config);

        return new MockSendResp(vendorMsgId);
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

    private VendorConfigSnapshot mergeConfig(VendorConfigSnapshot current, MockConfigReq req) {
        return new VendorConfigSnapshot(
                req.getDelayMs() != null ? req.getDelayMs() : current.delayMs(),
                req.getFailRate() != null ? req.getFailRate() : current.failRate(),
                req.getCallbackDelayMs() != null ? req.getCallbackDelayMs() : current.callbackDelayMs(),
                req.getCallbackFailRate() != null ? req.getCallbackFailRate() : current.callbackFailRate()
        );
    }
}
