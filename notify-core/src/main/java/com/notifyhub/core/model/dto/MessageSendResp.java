package com.notifyhub.core.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 统一消息发送响应参数。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class MessageSendResp {

    /** 中台全局唯一消息 ID */
    private String messageId;

    /** 当前消息流转状态 */
    private Integer status;
}
