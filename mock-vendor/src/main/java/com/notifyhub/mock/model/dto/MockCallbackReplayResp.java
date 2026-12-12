package com.notifyhub.mock.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 手动回执重放与乱序干扰测试响应体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MockCallbackReplayResp {

    /** 本次重放使用的供应商编码 */
    private String vendorCode;

    /** 中台全局唯一消息 ID */
    private String messageId;

    /** 供应商外部流水号 */
    private String vendorMsgId;

    /** 实际调用的中台回调 URL */
    private String callbackUrl;

    /** 是否使用并发模式执行 */
    private boolean concurrent;

    /** 计划重放总次数 */
    private int requestedCount;

    /** HTTP 返回 2xx 的成功次数 */
    private int successCount;

    /** HTTP 调用异常（4xx/5xx/超时/中断等）的失败次数 */
    private int failedCount;

    /** 按序号排列的逐次重放结果 */
    private List<MockCallbackReplayAttemptResp> attempts;
}
