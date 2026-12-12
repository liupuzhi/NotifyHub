package com.notifyhub.mock.model.dto;

/**
 * 单次回执重放执行结果明细。
 */
public record MockCallbackReplayAttemptResp(
        int sequence,
        int status,
        boolean delivered,
        String failReason,
        boolean httpSuccess,
        Integer httpStatus,
        String responseBody,
        String errorMessage
) {
}
