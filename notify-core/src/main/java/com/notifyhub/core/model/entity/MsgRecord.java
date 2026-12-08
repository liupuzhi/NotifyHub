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
 * 消息发送流水明细实体，对应表 msg_record。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("msg_record")
public class MsgRecord {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 中台全局唯一消息ID */
    private String messageId;

    /** 上游业务防重ID */
    private String bizId;

    /** 模板编码 */
    private String templateCode;

    /** 接收人(手机号/邮箱) */
    private String receiver;

    /** 渲染后的最终文案 */
    private String renderedContent;

    /** 实际供应商编码 */
    private String vendorCode;

    /** 供应商返回的外部流水号 */
    private String vendorMsgId;

    /** 状态: 10-已受理 20-通道已受理 30-已送达 40-终态失败 */
    private Integer status;

    /** 失败或拦截原因 */
    private String failReason;

    /** 失败错误码（结构化，便于按原因分类处理） */
    private Integer errorCode;

    /** 是否需要人工介入: 1-是 0-否 */
    private Integer manualReview;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
