package com.notifyhub.mock.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 模拟外部供应商短信发送响应体。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class MockSendResp {

    /** 外部供应商生成的流水号 */
    private String vendorMsgId;
}
