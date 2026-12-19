package com.notifyhub.core.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 群发任务持久化元数据与终态统计表实体（对应 msg_batch_task）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("msg_batch_task")
public class MsgBatchTask {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String taskId;

    private String templateCode;

    private String fileName;

    /** RUNNING / COMPLETED / CANCELLED / FAILED */
    private String status;

    private Long totalLines;

    private Long validCount;

    private Long invalidCount;

    private Long blacklistedCount;

    private Integer dispatchedBatches;

    private Long dispatchedItems;

    private String failReason;

    private LocalDateTime cancelledAt;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
