package com.notifyhub.core.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 群发任务秒级撤回响应体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BatchTaskCancelResp {

    /** 群发任务全局唯一 ID */
    private String taskId;

    /** 撤回后的任务状态（CANCELLED） */
    private String status;

    /** 撤回触发时间（ISO-8601） */
    private String cancelledAt;

    /** 该任务此前是否已被撤回（幂等重复调用时为 true） */
    private boolean alreadyCancelled;

    /** RocketMQ 撤回广播是否投递成功（Redis 撤回标记已落盘，失败时由消费端短缓存过期后兜底收敛） */
    private boolean broadcastSent;
}
