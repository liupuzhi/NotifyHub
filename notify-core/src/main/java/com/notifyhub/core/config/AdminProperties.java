package com.notifyhub.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 管理端（/api/v1/admin/**）鉴权与 CORS 配置。
 */
@Data
@Component
@ConfigurationProperties(prefix = "notify.admin")
public class AdminProperties {

    /** 是否开启管理端 JWT 鉴权（本地开发可置 false 一键免密） */
    private boolean authEnabled = true;

    /** 管理员登录用户名（建议生产通过环境变量 NOTIFY_ADMIN_USERNAME 注入） */
    private String username = "admin";

    /** 管理员登录密码（建议生产通过环境变量 NOTIFY_ADMIN_PASSWORD 注入） */
    private String password = "admin123";

    /** HS256 JWT 签名密钥（建议生产通过环境变量 NOTIFY_ADMIN_JWT_SECRET 注入） */
    private String jwtSecret = "notifyhub-local-dev-jwt-secret-please-override-in-prod-2026";

    /** JWT 有效期（秒），默认 24 小时 */
    private long tokenTtlSeconds = 86400L;

    /** 开发环境允许的跨域来源列表 */
    private List<String> allowedOrigins = List.of(
            "http://localhost:5173",
            "http://127.0.0.1:5173",
            "http://localhost:4173",
            "http://127.0.0.1:4173"
    );
}
