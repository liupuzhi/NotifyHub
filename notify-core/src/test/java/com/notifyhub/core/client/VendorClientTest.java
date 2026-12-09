package com.notifyhub.core.client;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.config.VendorProperties;
import com.notifyhub.core.model.dto.VendorDeliveryQueryResp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
    void shouldMapHttpErrorToVendorRejected() {
        mockServer.expect(requestTo(VENDOR_A_URL))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("mock vendor error"));

        BizException ex = assertThrows(BizException.class,
                () -> vendorClient.sendViaVendorA("MSG_002", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), ex.getCode());
        mockServer.verify();
    }

    @Test
    void shouldMapMissingVendorMsgIdToVendorRejected() {
        mockServer.expect(requestTo(VENDOR_A_URL))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        BizException ex = assertThrows(BizException.class,
                () -> vendorClient.sendViaVendorA("MSG_003", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), ex.getCode());
        mockServer.verify();
    }

    @Test
    void shouldMapReadTimeoutToVendorTimeout() {
        mockServer.expect(requestTo(VENDOR_A_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException("Read timed out",
                            new SocketTimeoutException("Read timed out"));
                });

        BizException ex = assertThrows(BizException.class,
                () -> vendorClient.sendViaVendorA("MSG_004", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), ex.getCode());
        mockServer.verify();
    }

    @Test
    void shouldMapConnectFailureToVendorUnreachable() {
        mockServer.expect(requestTo(VENDOR_A_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException("Connection refused",
                            new ConnectException("Connection refused"));
                });

        BizException ex = assertThrows(BizException.class,
                () -> vendorClient.sendViaVendorA("MSG_005", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_UNREACHABLE.getCode(), ex.getCode());
        mockServer.verify();
    }

    @Test
    void shouldTreatUnclassifiedClientErrorAsVendorTimeout() {
        mockServer.expect(requestTo(VENDOR_A_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException("unknown transport failure");
                });

        BizException ex = assertThrows(BizException.class,
                () -> vendorClient.sendViaVendorA("MSG_006", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), ex.getCode());
        mockServer.verify();
    }

    @Test
    void shouldDetectNestedCauseForDefinitelyNotSent() {
        IOException wrapped = new IOException("outer", new SocketTimeoutException("Read timed out"));
        ResourceAccessException timeoutEx = new ResourceAccessException("wrapper", wrapped);
        assertFalse(vendorClient.isDefinitelyNotSent(timeoutEx), "读超时不可判定未送达");

        ResourceAccessException connectEx = new ResourceAccessException("wrapper",
                new ConnectException("Connection refused"));
        assertTrue(vendorClient.isDefinitelyNotSent(connectEx), "连接失败可判定未送达");

        ResourceAccessException unknownEx = new ResourceAccessException("unknown");
        assertFalse(vendorClient.isDefinitelyNotSent(unknownEx), "无法识别时保守判为可能已送达");
    }

    @Test
    void shouldQueryDeliveryStatusAndDegradeToNullOnHttpError() {
        mockServer.expect(requestTo("http://localhost:8081/mock/vendor-a/messages/MSG_Q_1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "vendorCode": "VENDOR_A",
                          "messageId": "MSG_Q_1",
                          "vendorMsgId": "VA_Q_1",
                          "deliveryStatus": "DELIVERED"
                        }
                        """, MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("http://localhost:8081/mock/vendor-a/messages/MSG_Q_ERR"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        VendorDeliveryQueryResp resp = vendorClient.queryDeliveryStatus("VENDOR_A", "MSG_Q_1");
        assertEquals(VendorDeliveryQueryResp.STATUS_DELIVERED, resp.getDeliveryStatus());
        assertEquals("VA_Q_1", resp.getVendorMsgId());

        assertEquals(null, vendorClient.queryDeliveryStatus("VENDOR_A", "MSG_Q_ERR"));
        mockServer.verify();
    }
}
