package com.notifyhub.core.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 大流量人群包群发任务提交响应体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BatchTaskSubmitResp {

    /** 群发任务全局唯一 ID */
    private String taskId;

    /** 模板编码 */
    private String templateCode;

    /** 初始任务状态（RUNNING） */
    private String status;
}
