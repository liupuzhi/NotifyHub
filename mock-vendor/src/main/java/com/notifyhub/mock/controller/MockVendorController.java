package com.notifyhub.mock.controller;

import com.notifyhub.mock.model.MockVendorType;
import com.notifyhub.mock.model.dto.MockCallbackReplayReq;
import com.notifyhub.mock.model.dto.MockCallbackReplayResp;
import com.notifyhub.mock.model.dto.MockConfigReq;
import com.notifyhub.mock.model.dto.MockConfigResp;
import com.notifyhub.mock.model.dto.MockQueryResp;
import com.notifyhub.mock.model.dto.MockSendReq;
import com.notifyhub.mock.model.dto.MockSendResp;
import com.notifyhub.mock.service.MockVendorService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 模拟外部短信供应商接收接口。
 */
@RestController
@RequestMapping("/mock")
@RequiredArgsConstructor
public class MockVendorController {

    private final MockVendorService mockVendorService;

    /**
     * 模拟主短信供应商 VENDOR_A 收单接口。
     */
    @PostMapping("/vendor-a/send")
    public MockSendResp sendViaVendorA(@RequestBody MockSendReq req) {
        return mockVendorService.send(MockVendorType.VENDOR_A, req);
    }

    /**
     * 模拟备用短信供应商 VENDOR_B 收单接口。
     */
    @PostMapping("/vendor-b/send")
    public MockSendResp sendViaVendorB(@RequestBody MockSendReq req) {
        return mockVendorService.send(MockVendorType.VENDOR_B, req);
    }

    /**
     * 主短信供应商 VENDOR_A 投递状态主动查单接口。
     */
    @GetMapping("/vendor-a/messages/{messageId}")
    public MockQueryResp queryVendorAStatus(@PathVariable String messageId) {
        return mockVendorService.queryStatus(MockVendorType.VENDOR_A, messageId);
    }

    /**
     * 备用短信供应商 VENDOR_B 投递状态主动查单接口。
     */
    @GetMapping("/vendor-b/messages/{messageId}")
    public MockQueryResp queryVendorBStatus(@PathVariable String messageId) {
        return mockVendorService.queryStatus(MockVendorType.VENDOR_B, messageId);
    }

    /**
     * 动态修改模拟供应商故障注入配置并返回当前配置与统计计数。
     */
    @PostMapping("/config")
    public MockConfigResp configure(@RequestBody(required = false) MockConfigReq req) {
        return mockVendorService.updateOrGetConfig(req);
    }

    /**
     * 手动连续或并发向中台重放短信回执（支持 30/40/20 混合干扰），验证状态机防重放与防乱序。
     */
    @PostMapping("/callback/replay")
    public MockCallbackReplayResp replayCallback(@RequestBody(required = false) MockCallbackReplayReq req) {
        return mockVendorService.replayCallbacks(req);
    }

    /**
     * 清空供应商侧幂等记录，供压测场景在运行前重置状态。
     */
    @PostMapping("/idempotency/reset")
    public Map<String, Object> resetIdempotency() {
        return Map.of("cleared", mockVendorService.resetIdempotency());
    }
}
