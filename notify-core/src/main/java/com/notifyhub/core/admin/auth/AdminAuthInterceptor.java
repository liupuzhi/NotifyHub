package com.notifyhub.core.admin.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.Result;
import com.notifyhub.core.config.AdminProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * 管理端轻量 JWT 鉴权拦截器：仅覆盖 /api/v1/admin/**，对原 /api/v1/** 业务与压测接口零侵入。
 */
@Component
@RequiredArgsConstructor
public class AdminAuthInterceptor implements HandlerInterceptor {

    public static final String ATTR_ADMIN_USERNAME = "notifyhub.admin.username";
    private static final String BEARER_PREFIX = "Bearer ";

    private final AdminProperties adminProperties;
    private final AdminJwtService adminJwtService;
    private final ObjectMapper objectMapper;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (HttpMethod.OPTIONS.matches(request.getMethod())) {
            return true;
        }
        if (!adminProperties.isAuthEnabled()) {
            request.setAttribute(ATTR_ADMIN_USERNAME, adminProperties.getUsername());
            return true;
        }

        String authHeader = request.getHeader("Authorization");
        String token = extractBearerToken(authHeader);
        Optional<AdminJwtService.AdminPrincipal> principal = adminJwtService.verifyToken(token);
        if (principal.isEmpty()) {
            writeUnauthorized(response);
            return false;
        }

        request.setAttribute(ATTR_ADMIN_USERNAME, principal.get().username());
        return true;
    }

    private String extractBearerToken(String header) {
        if (!StringUtils.hasText(header) || !header.startsWith(BEARER_PREFIX)) {
            return null;
        }
        return header.substring(BEARER_PREFIX.length()).trim();
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(Result.fail(ErrorCode.UNAUTHORIZED)));
    }
}
