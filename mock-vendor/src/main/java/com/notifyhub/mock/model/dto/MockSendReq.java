package com.notifyhub.mock.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 模拟外部供应商短信发送请求体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MockSendReq {

    /** 中台全局唯一消息 ID */
    private String messageId;

    /** 接收人 */
    private String receiver;

    /** 渲染后的短信文案 */
    private String content;
}
