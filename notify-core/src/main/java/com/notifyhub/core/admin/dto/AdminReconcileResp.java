package com.notifyhub.core.admin.dto;

import com.notifyhub.core.model.entity.MsgRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单条流水手动主动对账响应。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminReconcileResp {

    private String messageId;
    private int previousStatus;
    private int currentStatus;
    private String vendorQueryStatus;
    private boolean updated;
    private MsgRecord record;
}
