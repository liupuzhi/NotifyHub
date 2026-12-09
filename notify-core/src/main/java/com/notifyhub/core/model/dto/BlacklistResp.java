package com.notifyhub.core.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 黑名单操作响应体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BlacklistResp {

    /** 渠道类型（SMS / EMAIL） */
    private String channelType;

    /** 接收人（手机号或邮箱） */
    private String receiver;

    /** 当前是否处于黑名单中 */
    private boolean blacklisted;

    /** 本次操作是否实际修改了集合（首次拉黑为 true，重复拉黑幂等为 false） */
    private boolean changed;
}
