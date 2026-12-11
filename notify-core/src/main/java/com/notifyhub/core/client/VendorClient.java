package com.notifyhub.core.client;

import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.config.RestClientConfig;
import com.notifyhub.core.config.VendorProperties;
import com.notifyhub.core.model.dto.VendorDeliveryQueryResp;
import com.notifyhub.core.model.dto.VendorSendReq;
import com.notifyhub.core.model.dto.VendorSendResp;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.core5.http.ConnectionRequestTimeoutException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

/**
 * 外部短信供应商 HTTP 客户端：为主通道 {@code VENDOR_A} 与备用通道 {@code VENDOR_B}
 * 分别绑定独立的 {@link RestClient}（底层为隔离的 HttpClient 5 连接池）。
 *
 * <p>失败按「请求是否可能已送达」拆成三种错误码，供熔断切流与消费重投决策：</p>
 * <ul>
 *   <li>{@link ErrorCode#VENDOR_REJECTED}：HTTP 4xx/5xx（排除 408/502/504 网关超时），供应商明确拒绝，切流与重试安全</li>
 *   <li>{@link ErrorCode#VENDOR_UNREACHABLE}：连接池借用超时/TCP 建连失败或超时，请求未发出，切流与重试安全</li>
 *   <li>{@link ErrorCode#VENDOR_TIMEOUT}：读取超时或 408/502/504 网关超时，可能已投递，禁止自动重投或盲切备通道</li>
 * </ul>
 */
@Slf4j
@Component
public class VendorClient {

    public static final String VENDOR_A_CODE = "VENDOR_A";
    public static final String VENDOR_B_CODE = "VENDOR_B";

    private final RestClient vendorARestClient;
    private final RestClient vendorBRestClient;
    private final VendorProperties vendorProperties;

    @Autowired
    public VendorClient(@Qualifier(RestClientConfig.VENDOR_A_REST_CLIENT) RestClient vendorARestClient,
                        @Qualifier(RestClientConfig.VENDOR_B_REST_CLIENT) RestClient vendorBRestClient,
                        VendorProperties vendorProperties) {
        this.vendorARestClient = vendorARestClient;
        this.vendorBRestClient = vendorBRestClient;
        this.vendorProperties = vendorProperties;
    }

    /**
     * 同步调用主短信供应商 VENDOR_A（使用 VENDOR_A 独立连接池）并返回外部流水号。
     */
    public String sendViaVendorA(String messageId, String receiver, String content) {
        return sendViaVendor(VENDOR_A_CODE, vendorARestClient, vendorProperties.getVendorAUrl(),
                messageId, receiver, content);
    }

    /**
     * 同步调用备用短信供应商 VENDOR_B（使用 VENDOR_B 独立连接池）并返回外部流水号。
     */
    public String sendViaVendorB(String messageId, String receiver, String content) {
        return sendViaVendor(VENDOR_B_CODE, vendorBRestClient, vendorProperties.getVendorBUrl(),
                messageId, receiver, content);
    }

    /**
     * 主动向外部供应商查询指定消息的投递终态，按供应商路由至对应独立连接池。
     *
     * @param vendorCode 供应商编码（为空时默认查询主通道 VENDOR_A）
     * @param messageId  中台全局唯一消息 ID
     * @return 查单响应；查单地址未配置、网络不可达或协议异常时返回 {@code null}，由上层按退避/兜底处理
     */
    public VendorDeliveryQueryResp queryDeliveryStatus(String vendorCode, String messageId) {
        String effectiveVendor = normalizeVendorCode(vendorCode);
        String queryUrl = vendorProperties.resolveQueryUrl(effectiveVendor);
        if (!StringUtils.hasText(queryUrl)) {
            log.warn("未配置供应商主动查单地址: vendorCode={}, messageId={}", effectiveVendor, messageId);
            return null;
        }
        RestClient client = resolveRestClient(effectiveVendor);
        try {
            VendorDeliveryQueryResp resp = client.get()
                    .uri(queryUrl, messageId)
                    .retrieve()
                    .body(VendorDeliveryQueryResp.class);
            if (resp == null || !StringUtils.hasText(resp.getDeliveryStatus())) {
                log.warn("主动查单响应缺少有效 deliveryStatus: vendorCode={}, messageId={}, resp={}",
                        effectiveVendor, messageId, resp);
                return null;
            }
            if (!StringUtils.hasText(resp.getVendorCode())) {
                resp.setVendorCode(effectiveVendor);
            }
            return resp;
        } catch (RestClientException ex) {
            log.warn("主动向供应商查单失败，将留待下次退避或兜底处理: vendorCode={}, messageId={}, error={}",
                    effectiveVendor, messageId, ex.getMessage());
            return null;
        }
    }

    private String sendViaVendor(String vendorCode,
                                 RestClient restClient,
                                 String sendUrl,
                                 String messageId,
                                 String receiver,
                                 String content) {
        if (!StringUtils.hasText(sendUrl)) {
            log.error("未配置供应商发送接口地址: vendorCode={}, messageId={}", vendorCode, messageId);
            throw new VendorCallException(ErrorCode.VENDOR_UNREACHABLE, vendorCode,
                    "未配置" + vendorCode + "发送接口地址");
        }

        VendorSendReq req = VendorSendReq.builder()
                .messageId(messageId)
                .receiver(receiver)
                .content(content)
                .build();

        try {
            VendorSendResp resp = restClient.post()
                    .uri(sendUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(req)
                    .retrieve()
                    .body(VendorSendResp.class);

            if (resp == null || !StringUtils.hasText(resp.getVendorMsgId())) {
                log.warn("{}响应缺少有效vendorMsgId: messageId={}, resp={}", vendorCode, messageId, resp);
                // 供应商返回成功却无流水号，属契约异常，按明确拒绝处理
                throw new VendorCallException(ErrorCode.VENDOR_REJECTED, vendorCode,
                        vendorCode + "未返回有效流水号");
            }
            return resp.getVendorMsgId().trim();
        } catch (RestClientResponseException ex) {
            int statusCode = ex.getStatusCode().value();
            if (isAmbiguousTimeoutStatus(statusCode)) {
                log.warn("调用{}返回超时状态，结果未知: messageId={}, status={}, body={}",
                        vendorCode, messageId, statusCode, ex.getResponseBodyAsString());
                throw new VendorCallException(ErrorCode.VENDOR_TIMEOUT, vendorCode,
                        vendorCode + "返回超时状态(" + statusCode + ")，结果未知");
            }
            log.warn("调用{}返回异常状态: messageId={}, status={}, body={}",
                    vendorCode, messageId, statusCode, ex.getResponseBodyAsString());
            throw new VendorCallException(ErrorCode.VENDOR_REJECTED, vendorCode,
                    vendorCode + "返回异常状态: " + statusCode);
        } catch (ResourceAccessException ex) {
            if (isDefinitelyNotSent(ex)) {
                log.warn("调用{}无法连接或连接池借用超时: messageId={}, error={}",
                        vendorCode, messageId, ex.getMessage());
                throw new VendorCallException(ErrorCode.VENDOR_UNREACHABLE, vendorCode,
                        "调用" + vendorCode + "失败: " + ex.getMessage());
            }
            // 无法确认连接建立后是否已送达，保守按「结果未知」处理，避免重复发送
            log.warn("调用{}失败，结果未知: messageId={}, error={}", vendorCode, messageId, ex.getMessage());
            throw new VendorCallException(ErrorCode.VENDOR_TIMEOUT, vendorCode,
                    "调用" + vendorCode + "失败，结果未知: " + ex.getMessage());
        } catch (RestClientException ex) {
            // 其余客户端异常（含响应体读取期间超时）无法判定请求是否已送达，一律按结果未知处理
            log.warn("调用{}失败，结果未知: messageId={}, error={}", vendorCode, messageId, ex.getMessage());
            throw new VendorCallException(ErrorCode.VENDOR_TIMEOUT, vendorCode,
                    "调用" + vendorCode + "失败，结果未知: " + ex.getMessage());
        }
    }

    private RestClient resolveRestClient(String vendorCode) {
        return VENDOR_B_CODE.equalsIgnoreCase(vendorCode) ? vendorBRestClient : vendorARestClient;
    }

    private String normalizeVendorCode(String vendorCode) {
        if (!StringUtils.hasText(vendorCode)) {
            return VENDOR_A_CODE;
        }
        String trimmed = vendorCode.trim();
        return VENDOR_B_CODE.equalsIgnoreCase(trimmed) ? VENDOR_B_CODE : trimmed;
    }

    private boolean isAmbiguousTimeoutStatus(int statusCode) {
        return statusCode == 408 || statusCode == 502 || statusCode == 504;
    }

    /**
     * 判断是否「确定请求未送达」。
     *
     * <p>仅当能确认为建连前失败（连接池借用超时、TCP 拒绝/建连超时、DNS/路由不可达）时返回 true；
     * 其余情况（含读取超时、无法识别的传输异常）一律按「可能已送达」处理，
     * 因为误判为未送达会导致重复发送。</p>
     */
    boolean isDefinitelyNotSent(ResourceAccessException ex) {
        Throwable cause = ex.getCause();
        while (cause != null) {
            // HttpClient 5 的 ConnectTimeoutException 继承自 SocketTimeoutException，必须优先判定
            if (cause instanceof ConnectException
                    || cause instanceof ConnectTimeoutException
                    || cause instanceof ConnectionRequestTimeoutException
                    || cause instanceof UnknownHostException
                    || cause instanceof NoRouteToHostException) {
                return true;
            }
            if (cause instanceof SocketTimeoutException) {
                return false;
            }
            cause = cause.getCause();
        }
        return false;
    }
}
