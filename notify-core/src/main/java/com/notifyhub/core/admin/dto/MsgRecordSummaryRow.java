package com.notifyhub.core.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * msg_record 窗口聚合投影行。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MsgRecordSummaryRow {

    private long totalCount;
    private long smsCount;
    private long emailCount;
    private long deliveredCount;
    private long failedCount;
    private long cancelledFailedCount;
    private long unknownCount;
    private long acceptedCount;
    private long sendingCount;
    private long vendorAcceptedCount;
    private long vendorACount;
    private long vendorBCount;
    private long emailMockCount;
}
