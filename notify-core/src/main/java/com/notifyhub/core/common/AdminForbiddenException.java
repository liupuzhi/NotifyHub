package com.notifyhub.core.common;

/**
 * 管理端权限或功能开关拒绝异常（返回 HTTP 403）。
 */
public class AdminForbiddenException extends RuntimeException {

    public AdminForbiddenException(String message) {
        super(message);
    }
}
