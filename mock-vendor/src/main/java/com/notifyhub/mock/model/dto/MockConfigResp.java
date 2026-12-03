package com.notifyhub.mock.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 动态故障注入配置接口响应体。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class MockConfigResp {

    /** 本次实际修改的供应商编码（纯查询时为 null） */
    private String updatedVendor;

    /** 各供应商当前配置与累计统计视图 */
    private Map<String, VendorStatusResp> vendors;
}
