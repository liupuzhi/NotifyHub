package com.notifyhub.core.client;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.config.VendorProperties;
import com.notifyhub.core.model.dto.VendorSendReq;
import com.notifyhub.core.model.dto.VendorSendResp;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 外部短信供应商 HTTP 客户端。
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
                throw new BizException(ErrorCode.VENDOR_CALL_FAILED, "VENDOR_A未返回有效流水号");
            }
            return resp.getVendorMsgId().trim();
        } catch (RestClientResponseException ex) {
            log.warn("调用VENDOR_A返回异常状态: messageId={}, status={}, body={}",
                    messageId, ex.getStatusCode().value(), ex.getResponseBodyAsString());
            throw new BizException(ErrorCode.VENDOR_CALL_FAILED,
                    "VENDOR_A返回异常状态: " + ex.getStatusCode().value());
        } catch (RestClientException ex) {
            log.warn("调用VENDOR_A失败: messageId={}, error={}", messageId, ex.getMessage());
            throw new BizException(ErrorCode.VENDOR_CALL_FAILED,
                    "调用VENDOR_A失败: " + ex.getMessage());
        }
    }
}
