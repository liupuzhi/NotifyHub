package com.notifyhub.core.mq;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 群发分片批消息中的单条明细。
 *
 * <p>在生产端流式分片时即生成稳定的 {@code messageId} 与 {@code bizId}，
 * 保证 RocketMQ 重投同一批次时消费端仍可按原标识做状态抢占去重。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BatchDispatchItem {

    /** 中台全局唯一消息 ID */
    private String messageId;

    /** 群发生成的幂等业务 ID（taskId + 行序号） */
    private String bizId;

    /** 接收人（手机号） */
    private String receiver;

    /** 渲染后的最终文案 */
    private String renderedContent;
}
