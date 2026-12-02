package com.notifyhub.core.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 调用模拟外部供应商发送短信的请求体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VendorSendReq {

    /** 中台全局唯一消息 ID */
    private String messageId;

    /** 接收人 */
    private String receiver;

    /** 渲染后的最终短信文案 */
    private String content;
}
