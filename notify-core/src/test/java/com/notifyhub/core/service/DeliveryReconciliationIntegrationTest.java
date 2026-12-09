package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 端到端 HTTP 主动查单对账集成测试：
 * 启动本地嵌入式 HTTP 服务模拟 mock-vendor 查单接口，验证真实 {@code VendorClient} →
 * {@code StuckStatusReaper} → {@code CallbackService} → MySQL 完整 Pull 收敛链路。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DeliveryReconciliationIntegrationTest {

    private static HttpServer vendorServer;
    private static int vendorPort;

    @Autowired
    private StuckStatusReaper reaper;

    @Autowired
    private MsgRecordMapper msgRecordMapper;

    @DynamicPropertySource
    static void registerVendorQueryServer(DynamicPropertyRegistry registry) throws IOException {
        if (vendorServer == null) {
            vendorServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            vendorServer.createContext("/mock/vendor-a/messages/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String messageId = path.substring(path.lastIndexOf('/') + 1);
                String body = switch (messageId) {
                    case "MSG_HTTP_20_OK" -> """
                            {"vendorCode":"VENDOR_A","messageId":"MSG_HTTP_20_OK","vendorMsgId":"VA_HTTP_20","deliveryStatus":"DELIVERED"}
                            """;
                    case "MSG_HTTP_45_OK" -> """
                            {"vendorCode":"VENDOR_A","messageId":"MSG_HTTP_45_OK","vendorMsgId":"VA_HTTP_45","deliveryStatus":"DELIVERED"}
                            """;
                    default -> """
                            {"vendorCode":"VENDOR_A","messageId":"%s","deliveryStatus":"NOT_FOUND"}
                            """.formatted(messageId);
                };
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            vendorServer.start();
            vendorPort = vendorServer.getAddress().getPort();
        }
        registry.add("notify.status.vendor-query-enabled", () -> "true");
        registry.add("notify.vendor.vendor-a-query-url",
                () -> "http://127.0.0.1:" + vendorPort + "/mock/vendor-a/messages/{messageId}");
    }

    @AfterAll
    static void stopServer() {
        if (vendorServer != null) {
            vendorServer.stop(0);
            vendorServer = null;
        }
    }

    @Test
    void shouldPullVendorQueryEndpointAndConvergeStale20And45ToDelivered30() {
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_HTTP_20_OK")
                .bizId("BIZ_HTTP_20_OK")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("错过回执的 20 短信")
                .vendorCode("VENDOR_A")
                .vendorMsgId("VA_HTTP_20")
                .status(MsgStatus.VENDOR_ACCEPTED)
                .build());
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_HTTP_45_OK")
                .bizId("BIZ_HTTP_45_OK")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("超时但实际已送达的 45 短信")
                .status(MsgStatus.UNKNOWN)
                .failReason("读超时")
                .manualReview(1)
                .build());

        LocalDateTime tenMinutesAgo = LocalDateTime.now().minusMinutes(10);
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .in(MsgRecord::getMessageId, java.util.List.of("MSG_HTTP_20_OK", "MSG_HTTP_45_OK"))
                .set(MsgRecord::getUpdateTime, tenMinutesAgo));

        assertEquals(1, reaper.reconcileStaleVendorAccepted());
        assertEquals(1, reaper.reapExpiredUnknown());

        MsgRecord r20 = msgRecordMapper.selectByMessageId("MSG_HTTP_20_OK");
        assertEquals(MsgStatus.DELIVERED, r20.getStatus());
        assertEquals(0, r20.getManualReview());

        MsgRecord r45 = msgRecordMapper.selectByMessageId("MSG_HTTP_45_OK");
        assertEquals(MsgStatus.DELIVERED, r45.getStatus());
        assertEquals("VENDOR_A", r45.getVendorCode());
        assertEquals("VA_HTTP_45", r45.getVendorMsgId());
        assertEquals(0, r45.getManualReview());
        assertNull(r45.getFailReason());
    }
}
