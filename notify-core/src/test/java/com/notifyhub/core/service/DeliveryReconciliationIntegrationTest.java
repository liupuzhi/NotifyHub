package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.common.ErrorCode;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 端到端 HTTP 主动查单对账集成测试：
 * 启动本地嵌入式 HTTP 服务模拟 mock-vendor 查单接口，验证真实 {@code VendorClient} →
 * {@code LocalStatusReaper} / {@code DeliveryReconciler} → {@code CallbackService} → MySQL 完整 Pull 收敛链路。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DeliveryReconciliationIntegrationTest {

    private static HttpServer vendorServer;
    private static int vendorPort;

    @Autowired
    private LocalStatusReaper localStatusReaper;

    @Autowired
    private DeliveryReconciler deliveryReconciler;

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
                    case "MSG_HTTP_15_OK" -> """
                            {"vendorCode":"VENDOR_A","messageId":"MSG_HTTP_15_OK","vendorMsgId":"VA_HTTP_15","deliveryStatus":"DELIVERED"}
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
    void shouldPullVendorQueryEndpointAndConvergeStale20And45And15ToDelivered30() {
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
                .errorCode(ErrorCode.VENDOR_TIMEOUT.getCode())
                .failReason("读超时")
                .build());
        msgRecordMapper.insert(MsgRecord.builder()
                .messageId("MSG_HTTP_15_OK")
                .bizId("BIZ_HTTP_15_OK")
                .templateCode("SMS_LOGIN_OTP")
                .channelType("SMS")
                .priority(1)
                .receiver("13800138000")
                .renderedContent("15 卡死后立即转 45 首查收敛")
                .status(MsgStatus.SENDING)
                .build());

        LocalDateTime tenMinutesAgo = LocalDateTime.now().minusMinutes(10);
        msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                .in(MsgRecord::getMessageId, List.of("MSG_HTTP_20_OK", "MSG_HTTP_45_OK", "MSG_HTTP_15_OK"))
                .set(MsgRecord::getUpdateTime, tenMinutesAgo));

        // 15 超时短信由本地扫尾转 45 且设 next_query_time=NOW()，无需再干等缓冲即可立刻被对账线程收敛
        assertEquals(1, localStatusReaper.handleStaleSending());
        MsgRecord afterSending = msgRecordMapper.selectByMessageId("MSG_HTTP_15_OK");
        assertEquals(MsgStatus.UNKNOWN, afterSending.getStatus());
        assertEquals(ErrorCode.VENDOR_TIMEOUT.getCode(), afterSending.getErrorCode());
        assertNotNull(afterSending.getNextQueryTime());

        assertEquals(1, deliveryReconciler.reconcileVendorAccepted());
        assertEquals(2, deliveryReconciler.reconcileUnknown());

        MsgRecord r20 = msgRecordMapper.selectByMessageId("MSG_HTTP_20_OK");
        assertEquals(MsgStatus.DELIVERED, r20.getStatus());

        MsgRecord r45 = msgRecordMapper.selectByMessageId("MSG_HTTP_45_OK");
        assertEquals(MsgStatus.DELIVERED, r45.getStatus());
        assertEquals("VENDOR_A", r45.getVendorCode());
        assertEquals("VA_HTTP_45", r45.getVendorMsgId());
        assertNull(r45.getFailReason());
        assertNull(r45.getErrorCode());

        MsgRecord r15 = msgRecordMapper.selectByMessageId("MSG_HTTP_15_OK");
        assertEquals(MsgStatus.DELIVERED, r15.getStatus());
        assertEquals("VA_HTTP_15", r15.getVendorMsgId());
        assertNull(r15.getErrorCode());
    }
}
