package com.notifyhub.mock.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 供应商侧业务幂等记录实体，对应表 vendor_idempotency。
 *
 * <p>并发正确性完全由唯一索引 {@code uk_vendor_message(vendor_code, message_id)} 保证：
 * 同一幂等键只有一次 {@code INSERT} 能成功，成功者才获得调用渠道的权限。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("vendor_idempotency")
public class VendorIdempotency {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 供应商编码: VENDOR_A / VENDOR_B */
    private String vendorCode;

    /** 中台全局唯一消息ID，幂等键组成部分 */
    private String messageId;

    /** 接收人，用于指纹校验 */
    private String receiver;

    /** 文案MD5，用于指纹校验 */
    private String contentHash;

    /** 状态: 0-发送中 1-已受理 */
    private Integer status;

    /** 成功后回填的外部流水号 */
    private String vendorMsgId;

    /** 投递结果: 0-待投递(PENDING) 1-已送达(DELIVERED) 2-投递失败(FAILED) */
    private Integer deliveryStatus;

    /** 投递失败原因 */
    private String failReason;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
