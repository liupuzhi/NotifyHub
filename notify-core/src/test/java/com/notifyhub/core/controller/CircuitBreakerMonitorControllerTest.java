package com.notifyhub.core.controller;

import com.notifyhub.core.common.ErrorCode;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 熔断器实时监控接口集成测试：验证 application.yml 中 vendorA 配置自动加载及状态流转面板输出。
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class CircuitBreakerMonitorControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @BeforeEach
    void setUp() {
        resetVendorA();
    }

    @AfterEach
    void tearDown() {
        resetVendorA();
    }

    private void resetVendorA() {
        circuitBreakerRegistry.find("vendorA").ifPresent(CircuitBreaker::reset);
    }

    @Test
    void shouldExposeInitialConfiguredVendorACircuitBreaker() throws Exception {
        mockMvc.perform(get("/api/v1/monitor/circuit-breakers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].state").value("CLOSED"))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].failureRate").value(-1.0))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].slowCallRate").value(-1.0))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].bufferedCalls").value(0))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].notPermittedCalls").value(0))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].slidingWindowType").value("COUNT_BASED"))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].slidingWindowSize").value(20))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].minimumNumberOfCalls").value(10))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].failureRateThreshold").value(50.0))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].slowCallRateThreshold").value(50.0))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].slowCallDurationThresholdMs").value(1000))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].permittedNumberOfCallsInHalfOpenState").value(5));
    }

    @Test
    void shouldReflectClosedOpenHalfOpenAndRecoveryLifecycle() throws Exception {
        CircuitBreaker vendorA = circuitBreakerRegistry.circuitBreaker("vendorA");

        // 1. 灌入 10 次调用（4 次成功 + 6 次失败，其中 2 次超过 1000ms 为慢调用）-> 失败率 60% 触发 OPEN
        for (int i = 0; i < 4; i++) {
            vendorA.onSuccess(50, TimeUnit.MILLISECONDS);
        }
        for (int i = 0; i < 4; i++) {
            vendorA.onError(100, TimeUnit.MILLISECONDS, new RuntimeException("vendor-500"));
        }
        for (int i = 0; i < 2; i++) {
            vendorA.onError(1500, TimeUnit.MILLISECONDS, new RuntimeException("vendor-slow-500"));
        }

        // OPEN 状态下发起 1 次被拒调用
        assertThrows(CallNotPermittedException.class,
                () -> vendorA.executeSupplier(() -> "should-be-rejected"));

        mockMvc.perform(get("/api/v1/monitor/circuit-breakers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].state").value("OPEN"))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].failureRate").value(60.0))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].slowCallRate").value(20.0))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].bufferedCalls").value(10))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].successfulCalls").value(4))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].failedCalls").value(6))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].slowCalls").value(2))
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].notPermittedCalls").value(1));

        // 2. 切入 HALF_OPEN 探测态，确认监控接口实时可见 HALF_OPEN
        vendorA.transitionToHalfOpenState();
        mockMvc.perform(get("/api/v1/monitor/circuit-breakers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].state").value("HALF_OPEN"));

        // 3. HALF_OPEN 放行 5 次正常快速探测全部成功 -> 自动回切 CLOSED
        for (int i = 0; i < 5; i++) {
            vendorA.executeSupplier(() -> "ok");
        }
        mockMvc.perform(get("/api/v1/monitor/circuit-breakers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.name == 'vendorA')].state").value("CLOSED"));
    }
}
