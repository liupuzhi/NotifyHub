package com.notifyhub.core.admin.controller;

import com.notifyhub.core.admin.auth.AdminAuthInterceptor;
import com.notifyhub.core.admin.auth.AdminJwtService;
import com.notifyhub.core.admin.dto.AdminLoginReq;
import com.notifyhub.core.admin.dto.AdminLoginResp;
import com.notifyhub.core.admin.dto.AdminMeResp;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.Result;
import com.notifyhub.core.config.AdminProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 管理端登录与当前身份接口。
 */
@RestController
@RequestMapping("/api/v1/admin/auth")
@RequiredArgsConstructor
public class AdminAuthController {

    private final AdminProperties adminProperties;
    private final AdminJwtService adminJwtService;

    @PostMapping("/login")
    public Result<AdminLoginResp> login(@Valid @RequestBody AdminLoginReq req) {
        String inputUser = req.getUsername().trim();
        String expectedUser = adminProperties.getUsername() == null ? "" : adminProperties.getUsername();
        String expectedPass = adminProperties.getPassword() == null ? "" : adminProperties.getPassword();

        boolean userMatch = MessageDigest.isEqual(
                inputUser.getBytes(StandardCharsets.UTF_8),
                expectedUser.getBytes(StandardCharsets.UTF_8));
        boolean passMatch = MessageDigest.isEqual(
                req.getPassword().getBytes(StandardCharsets.UTF_8),
                expectedPass.getBytes(StandardCharsets.UTF_8));
        if (!userMatch || !passMatch) {
            throw new BizException(ErrorCode.UNAUTHORIZED.getCode(), "用户名或密码错误");
        }

        AdminJwtService.IssuedToken issued = adminJwtService.issueToken(inputUser);
        return Result.success(AdminLoginResp.builder()
                .token(issued.token())
                .username(issued.username())
                .expiresAtEpochSeconds(issued.expiresAtEpochSeconds())
                .expiresInSeconds(issued.expiresInSeconds())
                .build());
    }

    @GetMapping("/me")
    public Result<AdminMeResp> me(HttpServletRequest request) {
        Object attr = request.getAttribute(AdminAuthInterceptor.ATTR_ADMIN_USERNAME);
        String username = attr instanceof String s ? s : adminProperties.getUsername();
        return Result.success(AdminMeResp.builder()
                .username(username)
                .authEnabled(adminProperties.isAuthEnabled())
                .build());
    }
}
