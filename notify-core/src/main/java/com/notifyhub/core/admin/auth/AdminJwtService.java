package com.notifyhub.core.admin.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.config.AdminProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 轻量无外部依赖的 HS256 JWT 签发与校验服务（仅用于管理端 /api/v1/admin/**）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminJwtService {

    private static final String HEADER_JSON = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

    private final AdminProperties adminProperties;
    private final ObjectMapper objectMapper;

    public IssuedToken issueToken(String username) {
        long nowEpochSeconds = Instant.now().getEpochSecond();
        long ttl = Math.max(60L, adminProperties.getTokenTtlSeconds());
        long expEpochSeconds = nowEpochSeconds + ttl;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", username);
        payload.put("iat", nowEpochSeconds);
        payload.put("exp", expEpochSeconds);

        try {
            String headerB64 = URL_ENCODER.encodeToString(HEADER_JSON.getBytes(StandardCharsets.UTF_8));
            String payloadB64 = URL_ENCODER.encodeToString(
                    objectMapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8));
            String signingInput = headerB64 + "." + payloadB64;
            String signatureB64 = URL_ENCODER.encodeToString(hmacSha256(signingInput));
            return new IssuedToken(signingInput + "." + signatureB64, username, expEpochSeconds, ttl);
        } catch (Exception ex) {
            throw new IllegalStateException("签发管理员 JWT 失败", ex);
        }
    }

    public Optional<AdminPrincipal> verifyToken(String token) {
        if (!StringUtils.hasText(token)) {
            return Optional.empty();
        }
        String[] parts = token.trim().split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = hmacSha256(signingInput);
            byte[] providedSig = URL_DECODER.decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, providedSig)) {
                return Optional.empty();
            }

            JsonNode header = objectMapper.readTree(URL_DECODER.decode(parts[0]));
            if (!"HS256".equals(header.path("alg").asText())) {
                return Optional.empty();
            }

            JsonNode payload = objectMapper.readTree(URL_DECODER.decode(parts[1]));
            String username = payload.path("sub").asText(null);
            long exp = payload.path("exp").asLong(0L);
            if (!StringUtils.hasText(username) || exp <= Instant.now().getEpochSecond()) {
                return Optional.empty();
            }
            return Optional.of(new AdminPrincipal(username, exp));
        } catch (Exception ex) {
            log.debug("校验管理员 JWT 失败: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private byte[] hmacSha256(String input) throws GeneralSecurityException {
        String secret = adminProperties.getJwtSecret();
        if (!StringUtils.hasText(secret)) {
            throw new IllegalStateException("notify.admin.jwt-secret 不能为空");
        }
        Mac mac = Mac.getInstance(HMAC_SHA256);
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
        return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
    }

    public record IssuedToken(String token, String username, long expiresAtEpochSeconds, long expiresInSeconds) {
    }

    public record AdminPrincipal(String username, long expiresAtEpochSeconds) {
    }
}
