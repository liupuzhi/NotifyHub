package com.notifyhub.core.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单个群发任务下游 msg_record 收敛聚合投影行。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskConvergenceRow {

    private long totalTracked;
    private long deliveredCount;
    private long cancelledFailedCount;
    private long otherFailedCount;
    private long inFlightCount;
    private long unknownCount;
}
