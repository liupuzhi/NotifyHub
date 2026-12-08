package com.notifyhub.mock.common;

import com.notifyhub.mock.model.MockVendorType;
import lombok.Getter;

/**
 * 同一幂等键被不同内容复用时抛出（映射为 HTTP 409）。
 *
 * <p>属于上游契约违规：同一条消息就应是同一份内容，静默复用旧流水号会掩盖串号问题。</p>
 */
@Getter
public class MockIdempotencyConflictException extends RuntimeException {

    private final MockVendorType vendorType;
    private final String messageId;

    public MockIdempotencyConflictException(MockVendorType vendorType, String messageId, String message) {
        super(message);
        this.vendorType = vendorType;
        this.messageId = messageId;
    }
}
