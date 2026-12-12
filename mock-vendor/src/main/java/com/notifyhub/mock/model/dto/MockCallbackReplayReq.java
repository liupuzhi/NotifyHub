package com.notifyhub.mock.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 手动回执重放与乱序干扰测试请求体。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MockCallbackReplayReq {

    /** 供应商编码：VENDOR_A 或 VENDOR_B（可选；未传时按 vendorMsgId 前缀推断，默认 VENDOR_A） */
    private String vendorCode;

    /** 中台全局唯一消息 ID（与 vendorMsgId 至少传一个） */
    private String messageId;

    /** 供应商外部流水号（与 messageId 至少传一个） */
    private String vendorMsgId;

    /** 重放总次数（未传时：指定 statuses 则取其长度，否则默认 1；范围 1 ~ 100） */
    private Integer count;

    /** 单一模式下的送达结果（未传 statuses 时生效，默认 true 即 30 已送达） */
    private Boolean delivered;

    /**
     * 自定义每次重放的目标状态序列（仅支持 20-通道已受理干扰、30-已送达、40-终态失败）。
     * 指定时优先于 delivered；若同时指定 count，则按序列循环取满 count 次。
     */
    private List<Integer> statuses;

    /** 失败回执（40）使用的失败原因（可选，未传时使用默认重放失败文案） */
    private String failReason;

    /** 顺序模式下每次重放之间的间隔毫秒数（默认 0，范围 0 ~ 10000；并发模式下不可大于 0） */
    private Long intervalMs;

    /** 是否并发同时发起全部重放回调（默认 false，按顺序逐条推送） */
    private Boolean concurrent;
}
