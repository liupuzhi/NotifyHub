package com.notifyhub.core.client;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.config.VendorProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class VendorClientTest {

    private static final String VENDOR_A_URL = "http://localhost:8081/mock/vendor-a/send";

    private MockRestServiceServer mockServer;
    private VendorClient vendorClient;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();

        VendorProperties properties = new VendorProperties();
        properties.setVendorAUrl(VENDOR_A_URL);
        vendorClient = new VendorClient(builder.build(), properties);
    }

    @Test
    void shouldSendViaVendorAAndReturnVendorMsgId() {
        mockServer.expect(requestTo(VENDOR_A_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messageId").value("MSG_001"))
                .andExpect(jsonPath("$.receiver").value("13800138000"))
                .andExpect(jsonPath("$.content").value("验证码：123456"))
                .andRespond(withSuccess("{\"vendorMsgId\":\"VA_90001\"}", MediaType.APPLICATION_JSON));

        String vendorMsgId = vendorClient.sendViaVendorA("MSG_001", "13800138000", "验证码：123456");

        assertEquals("VA_90001", vendorMsgId);
        mockServer.verify();
    }

    @Test
    void shouldThrowBizExceptionWhenVendorAReturns500() {
        mockServer.expect(requestTo(VENDOR_A_URL))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("mock vendor error"));

        BizException ex = assertThrows(BizException.class,
                () -> vendorClient.sendViaVendorA("MSG_002", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_CALL_FAILED.getCode(), ex.getCode());
        mockServer.verify();
    }

    @Test
    void shouldThrowBizExceptionWhenVendorMsgIdMissing() {
        mockServer.expect(requestTo(VENDOR_A_URL))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        BizException ex = assertThrows(BizException.class,
                () -> vendorClient.sendViaVendorA("MSG_003", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_CALL_FAILED.getCode(), ex.getCode());
        mockServer.verify();
    }

    @Test
    void shouldThrowBizExceptionOnNetworkError() {
        mockServer.expect(requestTo(VENDOR_A_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException("Read timed out");
                });

        BizException ex = assertThrows(BizException.class,
                () -> vendorClient.sendViaVendorA("MSG_004", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_CALL_FAILED.getCode(), ex.getCode());
        mockServer.verify();
    }
}
