package com.notifyhub.core.client;

import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.config.VendorProperties;
import com.notifyhub.core.model.dto.VendorDeliveryQueryResp;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.HttpHostConnectException;
import org.apache.hc.core5.http.ConnectionRequestTimeoutException;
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
import java.net.UnknownHostException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class VendorClientTest {

    private static final String VENDOR_A_URL = "http://localhost:8081/mock/vendor-a/send";
    private static final String VENDOR_B_URL = "http://localhost:8081/mock/vendor-b/send";

    private MockRestServiceServer mockServerA;
    private MockRestServiceServer mockServerB;
    private VendorClient vendorClient;

    @BeforeEach
    void setUp() {
        RestClient.Builder builderA = RestClient.builder();
        RestClient.Builder builderB = RestClient.builder();
        mockServerA = MockRestServiceServer.bindTo(builderA).build();
        mockServerB = MockRestServiceServer.bindTo(builderB).build();

        VendorProperties properties = new VendorProperties();
        properties.setVendorAUrl(VENDOR_A_URL);
        properties.setVendorBUrl(VENDOR_B_URL);
        vendorClient = new VendorClient(builderA.build(), builderB.build(), properties);
    }

    @Test
    void shouldSendViaVendorAAndVendorBUsingIsolatedClients() {
        mockServerA.expect(requestTo(VENDOR_A_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messageId").value("MSG_001"))
                .andExpect(jsonPath("$.receiver").value("13800138000"))
                .andExpect(jsonPath("$.content").value("验证码：123456"))
                .andRespond(withSuccess("{\"vendorMsgId\":\"VA_90001\"}", MediaType.APPLICATION_JSON));

        mockServerB.expect(requestTo(VENDOR_B_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.messageId").value("MSG_002"))
                .andExpect(jsonPath("$.receiver").value("13800138001"))
                .andExpect(jsonPath("$.content").value("验证码：654321"))
                .andRespond(withSuccess("{\"vendorMsgId\":\"VB_90002\"}", MediaType.APPLICATION_JSON));

        assertEquals("VA_90001", vendorClient.sendViaVendorA("MSG_001", "13800138000", "验证码：123456"));
        assertEquals("VB_90002", vendorClient.sendViaVendorB("MSG_002", "13800138001", "验证码：654321"));

        mockServerA.verify();
        mockServerB.verify();
    }

    @Test
    void shouldMapHttp500ToVendorRejectedWithVendorCode() {
        mockServerA.expect(requestTo(VENDOR_A_URL))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("mock vendor error"));

        VendorCallException ex = assertThrows(VendorCallException.class,
                () -> vendorClient.sendViaVendorA("MSG_002", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), ex.getCode());
        assertEquals(VendorClient.VENDOR_A_CODE, ex.getVendorCode());
        mockServerA.verify();
    }

    @Test
    void shouldMapGatewayTimeoutStatusesToVendorTimeout() {
        mockServerA.expect(requestTo(VENDOR_A_URL))
                .andRespond(withStatus(HttpStatus.GATEWAY_TIMEOUT).body("504 timeout"));
        mockServerB.expect(requestTo(VENDOR_B_URL))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY).body("502 bad gateway"));

        VendorCallException exA = assertThrows(VendorCallException.class,
                () -> vendorClient.sendViaVendorA("MSG_504", "13800138000", "验证码：123456"));
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), exA.getCode());
        assertEquals(VendorClient.VENDOR_A_CODE, exA.getVendorCode());

        VendorCallException exB = assertThrows(VendorCallException.class,
                () -> vendorClient.sendViaVendorB("MSG_502", "13800138000", "验证码：123456"));
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), exB.getCode());
        assertEquals(VendorClient.VENDOR_B_CODE, exB.getVendorCode());

        mockServerA.verify();
        mockServerB.verify();
    }

    @Test
    void shouldMapMissingVendorMsgIdToVendorRejected() {
        mockServerA.expect(requestTo(VENDOR_A_URL))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        VendorCallException ex = assertThrows(VendorCallException.class,
                () -> vendorClient.sendViaVendorA("MSG_003", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_REJECTED.getCode(), ex.getCode());
        assertEquals(VendorClient.VENDOR_A_CODE, ex.getVendorCode());
        mockServerA.verify();
    }

    @Test
    void shouldMapReadTimeoutToVendorTimeout() {
        mockServerA.expect(requestTo(VENDOR_A_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException("Read timed out",
                            new SocketTimeoutException("Read timed out"));
                });

        VendorCallException ex = assertThrows(VendorCallException.class,
                () -> vendorClient.sendViaVendorA("MSG_004", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), ex.getCode());
        assertEquals(VendorClient.VENDOR_A_CODE, ex.getVendorCode());
        mockServerA.verify();
    }

    @Test
    void shouldMapConnectAndPoolLeaseFailuresToVendorUnreachable() {
        mockServerA.expect(requestTo(VENDOR_A_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException("Connection refused",
                            new ConnectException("Connection refused"));
                });
        mockServerA.expect(requestTo(VENDOR_A_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException("Connect timed out",
                            new ConnectTimeoutException("Connect timed out"));
                });
        mockServerB.expect(requestTo(VENDOR_B_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException("Pool exhausted",
                            new ConnectionRequestTimeoutException("Timeout waiting for connection from pool"));
                });

        VendorCallException refused = assertThrows(VendorCallException.class,
                () -> vendorClient.sendViaVendorA("MSG_005", "13800138000", "验证码：123456"));
        assertEquals(ErrorCode.VENDOR_UNREACHABLE.getCode(), refused.getCode());
        assertEquals(VendorClient.VENDOR_A_CODE, refused.getVendorCode());

        VendorCallException connectTimeout = assertThrows(VendorCallException.class,
                () -> vendorClient.sendViaVendorA("MSG_006", "13800138000", "验证码：123456"));
        assertEquals(ErrorCode.VENDOR_UNREACHABLE.getCode(), connectTimeout.getCode());
        assertEquals(VendorClient.VENDOR_A_CODE, connectTimeout.getVendorCode());

        VendorCallException poolTimeout = assertThrows(VendorCallException.class,
                () -> vendorClient.sendViaVendorB("MSG_007", "13800138000", "验证码：123456"));
        assertEquals(ErrorCode.VENDOR_UNREACHABLE.getCode(), poolTimeout.getCode());
        assertEquals(VendorClient.VENDOR_B_CODE, poolTimeout.getVendorCode());

        mockServerA.verify();
        mockServerB.verify();
    }

    @Test
    void shouldTreatUnclassifiedClientErrorAsVendorTimeout() {
        mockServerA.expect(requestTo(VENDOR_A_URL))
                .andRespond(request -> {
                    throw new ResourceAccessException("unknown transport failure");
                });

        VendorCallException ex = assertThrows(VendorCallException.class,
                () -> vendorClient.sendViaVendorA("MSG_008", "13800138000", "验证码：123456"));

        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), ex.getCode());
        mockServerA.verify();
    }

    @Test
    void shouldDetectNestedCauseForDefinitelyNotSent() {
        IOException wrappedReadTimeout = new IOException("outer", new SocketTimeoutException("Read timed out"));
        assertFalse(vendorClient.isDefinitelyNotSent(new ResourceAccessException("wrapper", wrappedReadTimeout)),
                "读超时不可判定未送达");

        assertTrue(vendorClient.isDefinitelyNotSent(new ResourceAccessException("wrapper",
                new ConnectException("Connection refused"))), "连接拒绝可判定未送达");
        assertTrue(vendorClient.isDefinitelyNotSent(new ResourceAccessException("wrapper",
                new HttpHostConnectException("Connection refused"))), "HttpClient 5 连接拒绝可判定未送达");
        assertTrue(vendorClient.isDefinitelyNotSent(new ResourceAccessException("wrapper",
                new ConnectTimeoutException("Connect timed out"))), "建连超时虽继承 SocketTimeoutException 仍属未送达");
        assertTrue(vendorClient.isDefinitelyNotSent(new ResourceAccessException("wrapper",
                new ConnectionRequestTimeoutException("Pool timeout"))), "连接池借用超时属未送达");
        assertTrue(vendorClient.isDefinitelyNotSent(new ResourceAccessException("wrapper",
                new UnknownHostException("unknown host"))), "DNS 解析失败属未送达");

        assertFalse(vendorClient.isDefinitelyNotSent(new ResourceAccessException("unknown")),
                "无法识别时保守判为可能已送达");
    }

    @Test
    void shouldQueryDeliveryStatusViaVendorSpecificIsolatedClient() {
        mockServerA.expect(requestTo("http://localhost:8081/mock/vendor-a/messages/MSG_Q_A"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "vendorCode": "VENDOR_A",
                          "messageId": "MSG_Q_A",
                          "vendorMsgId": "VA_Q_1",
                          "deliveryStatus": "DELIVERED"
                        }
                        """, MediaType.APPLICATION_JSON));
        mockServerB.expect(requestTo("http://localhost:8081/mock/vendor-b/messages/MSG_Q_B"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "vendorCode": "VENDOR_B",
                          "messageId": "MSG_Q_B",
                          "vendorMsgId": "VB_Q_1",
                          "deliveryStatus": "DELIVERED"
                        }
                        """, MediaType.APPLICATION_JSON));
        mockServerA.expect(requestTo("http://localhost:8081/mock/vendor-a/messages/MSG_Q_ERR"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        VendorDeliveryQueryResp respA = vendorClient.queryDeliveryStatus("VENDOR_A", "MSG_Q_A");
        assertEquals(VendorDeliveryQueryResp.STATUS_DELIVERED, respA.getDeliveryStatus());
        assertEquals("VA_Q_1", respA.getVendorMsgId());

        VendorDeliveryQueryResp respB = vendorClient.queryDeliveryStatus("VENDOR_B", "MSG_Q_B");
        assertEquals(VendorDeliveryQueryResp.STATUS_DELIVERED, respB.getDeliveryStatus());
        assertEquals("VB_Q_1", respB.getVendorMsgId());

        assertNull(vendorClient.queryDeliveryStatus("VENDOR_A", "MSG_Q_ERR"));

        mockServerA.verify();
        mockServerB.verify();
    }
}
