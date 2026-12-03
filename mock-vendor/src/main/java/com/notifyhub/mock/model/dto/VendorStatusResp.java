package com.notifyhub.mock.model.dto;

import com.notifyhub.mock.model.VendorConfigSnapshot;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单个模拟供应商当前配置与统计计数视图。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class VendorStatusResp {

    /** 供应商编码 */
    private String vendorCode;

    /** 当前生效配置快照 */
    private VendorConfigSnapshot config;

    /** 累计接单与回执统计 */
    private VendorStatsSnapshot stats;
}
