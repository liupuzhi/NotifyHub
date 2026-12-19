package com.notifyhub.core.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 群发任务双阶段视图响应（阶段一：流式分片入队；阶段二：下游投递收敛）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminBatchTaskResp {

    // 阶段一：流式分片入队（Redis + msg_batch_task 融合）
    private String taskId;
    private String templateCode;
    private String fileName;
    private String status;
    private long totalLines;
    private long validCount;
    private long invalidCount;
    private long blacklistedCount;
    private int dispatchedBatches;
    private long dispatchedItems;
    private String failReason;
    private LocalDateTime cancelledAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    // 阶段二：下游投递收敛（按 biz_id LIKE '{taskId}_%' 聚合 msg_record）
    private long totalTracked;
    private long deliveredCount;
    private long cancelledFailedCount;
    private long otherFailedCount;
    private long inFlightCount;
    private long unknownCount;

    /** 是否处于宽容撤回窗口（RUNNING 或 24h 内仍有在途/待收敛消息） */
    private boolean canCancel;
}
