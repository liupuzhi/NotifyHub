package com.notifyhub.core.admin.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.AdminForbiddenException;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.config.ChaosLabProperties;
import com.notifyhub.core.config.VendorProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.util.Collections;
import java.util.Map;

/**
 * 容灾与混沌演练代理服务：将 /api/v1/admin/chaos/** 安全转发至内网 mock-vendor，受 notify.chaos-lab.enabled 开关控制。
 */
@Slf4j
@Service
public class ChaosProxyService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final ChaosLabProperties chaosLabProperties;
    private final VendorProperties vendorProperties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public ChaosProxyService(ChaosLabProperties chaosLabProperties,
                             VendorProperties vendorProperties,
                             ObjectMapper objectMapper,
                             RestClient.Builder restClientBuilder) {
        this.chaosLabProperties = chaosLabProperties;
        this.vendorProperties = vendorProperties;
        this.objectMapper = objectMapper;

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.max(200, chaosLabProperties.getConnectTimeoutMs()));
        factory.setReadTimeout(Math.max(500, chaosLabProperties.getReadTimeoutMs()));
        this.restClient = restClientBuilder.requestFactory(factory).build();
    }

    public Map<String, Object> getVendorStatus() {
        ensureEnabled();
        return postMock("/mock/config", Collections.emptyMap());
    }

    public Map<String, Object> updateVendorConfig(Map<String, Object> body) {
        ensureEnabled();
        return postMock("/mock/config", body == null ? Collections.emptyMap() : body);
    }

    public Map<String, Object> replayCallbacks(Map<String, Object> body) {
        ensureEnabled();
        return postMock("/mock/callback/replay", body == null ? Collections.emptyMap() : body);
    }

    public Map<String, Object> resetIdempotency() {
        ensureEnabled();
        return postMock("/mock/idempotency/reset", null);
    }

    private void ensureEnabled() {
        if (!chaosLabProperties.isEnabled()) {
            throw new AdminForbiddenException("容灾演练台已关闭（notify.chaos-lab.enabled=false）");
        }
    }

    private Map<String, Object> postMock(String path, Object body) {
        String url = resolveMockVendorBaseUrl() + path;
        try {
            RestClient.RequestBodySpec spec = restClient.post().uri(url);
            String responseBody;
            if (body != null) {
                responseBody = spec.contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .body(String.class);
            } else {
                responseBody = spec.retrieve().body(String.class);
            }
            if (!StringUtils.hasText(responseBody)) {
                return Collections.emptyMap();
            }
            return objectMapper.readValue(responseBody, MAP_TYPE);
        } catch (RestClientResponseException ex) {
            String detail = extractMockErrorMessage(ex.getResponseBodyAsString(), ex.getMessage());
            if (ex.getStatusCode().is4xxClientError()) {
                throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "演练参数校验失败: " + detail);
            }
            log.warn("调用内网 mock-vendor 返回服务端异常: url={}, status={}, detail={}",
                    url, ex.getStatusCode().value(), detail);
            throw new BizException(ErrorCode.VENDOR_REJECTED.getCode(), "mock-vendor 执行失败: " + detail);
        } catch (RestClientException ex) {
            log.warn("无法连接内网 mock-vendor: url={}, error={}", url, ex.getMessage());
            throw new BizException(ErrorCode.VENDOR_UNREACHABLE.getCode(),
                    "无法连接内网 mock-vendor 演练服务（" + resolveMockVendorBaseUrl() + "）");
        } catch (Exception ex) {
            log.error("解析 mock-vendor 响应失败: url={}", url, ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR.getCode(), "解析 mock-vendor 响应失败");
        }
    }

    private String resolveMockVendorBaseUrl() {
        String configured = chaosLabProperties.getMockVendorBaseUrl();
        if (StringUtils.hasText(configured)) {
            return stripTrailingSlash(configured.trim());
        }
        String vendorAUrl = vendorProperties.getVendorAUrl();
        if (StringUtils.hasText(vendorAUrl)) {
            try {
                URI uri = URI.create(vendorAUrl.trim());
                if (uri.getScheme() != null && uri.getHost() != null) {
                    String portPart = uri.getPort() > 0 ? ":" + uri.getPort() : "";
                    return uri.getScheme() + "://" + uri.getHost() + portPart;
                }
            } catch (IllegalArgumentException ignored) {
                // fallback below
            }
        }
        return "http://localhost:8081";
    }

    private String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private String extractMockErrorMessage(String rawBody, String fallback) {
        if (!StringUtils.hasText(rawBody)) {
            return fallback;
        }
        try {
            JsonNode node = objectMapper.readTree(rawBody);
            if (node.hasNonNull("message")) {
                return node.get("message").asText();
            }
        } catch (Exception ignored) {
            // use raw body
        }
        return rawBody;
    }
}
