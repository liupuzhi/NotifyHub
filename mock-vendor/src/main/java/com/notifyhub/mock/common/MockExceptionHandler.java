package com.notifyhub.mock.common;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * 模拟供应商异常处理器，将故障注入异常映射为 HTTP 500。
 */
@Slf4j
@RestControllerAdvice
public class MockExceptionHandler {

    /**
     * 处理模拟通道故障异常，返回 HTTP 500 而不打印冗长堆栈。
     */
    @ExceptionHandler(MockVendorException.class)
    public ResponseEntity<Map<String, String>> handleMockVendorException(MockVendorException ex) {
        log.warn("模拟供应商故障响应: vendor={}, message={}", ex.getVendorType().getCode(), ex.getMessage());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of(
                        "vendorCode", ex.getVendorType().getCode(),
                        "message", ex.getMessage()
                ));
    }

    /**
     * 处理同一幂等键被不同内容复用，返回 HTTP 409。
     */
    @ExceptionHandler(MockIdempotencyConflictException.class)
    public ResponseEntity<Map<String, String>> handleIdempotencyConflict(MockIdempotencyConflictException ex) {
        log.warn("[ALERT] 幂等冲突响应: vendor={}, messageId={}, message={}",
                ex.getVendorType().getCode(), ex.getMessageId(), ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of(
                        "vendorCode", ex.getVendorType().getCode(),
                        "messageId", ex.getMessageId(),
                        "message", ex.getMessage()
                ));
    }

    /**
     * 处理配置参数校验异常，返回 HTTP 400。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("模拟供应商配置参数非法: message={}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("message", ex.getMessage()));
    }
}
