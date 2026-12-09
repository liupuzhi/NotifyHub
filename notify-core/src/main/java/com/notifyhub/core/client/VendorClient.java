package com.notifyhub.core.client;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.config.VendorProperties;
import com.notifyhub.core.model.dto.VendorDeliveryQueryResp;
import com.notifyhub.core.model.dto.VendorSendReq;
import com.notifyhub.core.model.dto.VendorSendResp;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;

/**
 * 外部短信供应商 HTTP 客户端。
 *
 * <p>失败按「请求是否可能已送达」拆成三种错误码，供消费端决定是否重投：</p>
 * <ul>
 *   <li>{@link ErrorCode#VENDOR_REJECTED}：HTTP 4xx/5xx，供应商明确拒绝，重试安全</li>
 *   <li>{@link ErrorCode#VENDOR_UNREACHABLE}：TCP 未建立，请求未送达，重试安全</li>
 *   <li>{@link ErrorCode#VENDOR_TIMEOUT}：读取超时，可能已投递，不可自动重试</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VendorClient {

    public static final String VENDOR_A_CODE = "VENDOR_A";

    private final RestClient vendorRestClient;
    private final VendorProperties vendorProperties;

    /**
     * 同步调用主短信供应商 VENDOR_A 并返回外部流水号。
     */
    public String sendViaVendorA(String messageId, String receiver, String content) {
        VendorSendReq req = VendorSendReq.builder()
                .messageId(messageId)
                .receiver(receiver)
                .content(content)
                .build();

        try {
            VendorSendResp resp = vendorRestClient.post()
                    .uri(vendorProperties.getVendorAUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(req)
                    .retrieve()
                    .body(VendorSendResp.class);

            if (resp == null || !StringUtils.hasText(resp.getVendorMsgId())) {
                log.warn("VENDOR_A响应缺少有效vendorMsgId: messageId={}, resp={}", messageId, resp);
                // 供应商返回成功却无流水号，属契约异常，按明确拒绝处理
                throw new BizException(ErrorCode.VENDOR_REJECTED, "VENDOR_A未返回有效流水号");
            }
            return resp.getVendorMsgId().trim();
        } catch (RestClientResponseException ex) {
            log.warn("调用VENDOR_A返回异常状态: messageId={}, status={}, body={}",
                    messageId, ex.getStatusCode().value(), ex.getResponseBodyAsString());
            throw new BizException(ErrorCode.VENDOR_REJECTED,
                    "VENDOR_A返回异常状态: " + ex.getStatusCode().value());
        } catch (ResourceAccessException ex) {
            if (isDefinitelyNotSent(ex)) {
                log.warn("调用VENDOR_A无法连接: messageId={}, error={}", messageId, ex.getMessage());
                throw new BizException(ErrorCode.VENDOR_UNREACHABLE,
                        "调用VENDOR_A失败: " + ex.getMessage());
            }
            // 无法确认连接是否建立，保守按「结果未知」处理，避免重复发送
            log.warn("调用VENDOR_A失败，结果未知: messageId={}, error={}", messageId, ex.getMessage());
            throw new BizException(ErrorCode.VENDOR_TIMEOUT,
                    "调用VENDOR_A失败，结果未知: " + ex.getMessage());
        } catch (RestClientException ex) {
            // 其余客户端异常（含响应体读取期间超时）无法判定请求是否已送达，一律按结果未知处理
            log.warn("调用VENDOR_A失败，结果未知: messageId={}, error={}", messageId, ex.getMessage());
            throw new BizException(ErrorCode.VENDOR_TIMEOUT,
                    "调用VENDOR_A失败，结果未知: " + ex.getMessage());
        }
    }

    /**
     * 主动向外部供应商查询指定消息的投递终态，供中台错过异步回调时对账收敛。
     *
     * @param vendorCode 供应商编码（为空时默认查询主通道 VENDOR_A）
     * @param messageId  中台全局唯一消息 ID
     * @return 查单响应；查单地址未配置、网络不可达或协议异常时返回 {@code null}，由上层按退避/兜底处理
     */
    public VendorDeliveryQueryResp queryDeliveryStatus(String vendorCode, String messageId) {
        String effectiveVendor = StringUtils.hasText(vendorCode) ? vendorCode.trim() : VENDOR_A_CODE;
        String queryUrl = vendorProperties.resolveQueryUrl(effectiveVendor);
        if (!StringUtils.hasText(queryUrl)) {
            log.warn("未配置供应商主动查单地址: vendorCode={}, messageId={}", effectiveVendor, messageId);
            return null;
        }
        try {
            VendorDeliveryQueryResp resp = vendorRestClient.get()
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

    /**
     * 判断是否「确定请求未送达」。
     *
     * <p>仅当能确认为连接建立失败（{@link ConnectException}）时才返回 true；
     * 其余情况（含读超时、无法识别的传输异常）一律按「可能已送达」处理，
     * 因为误判为未送达会导致重复发送。</p>
     */
    boolean isDefinitelyNotSent(ResourceAccessException ex) {
        Throwable cause = ex.getCause();
        while (cause != null) {
            if (cause instanceof ConnectException) {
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
