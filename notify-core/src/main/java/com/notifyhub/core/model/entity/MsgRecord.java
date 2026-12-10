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

    /** 渠道类型快照: SMS / EMAIL */
    private String channelType;

    /** 优先级快照: 1-高优 2-低优 */
    private Integer priority;

    /** 接收人(手机号/邮箱) */
    private String receiver;

    /** 渲染后的最终文案 */
    private String renderedContent;

    /** 实际供应商编码 */
    private String vendorCode;

    /** 供应商返回的外部流水号 */
    private String vendorMsgId;

    /** 状态: 10-已受理 15-发送中 20-通道已受理 30-已送达 40-终态失败 45-结果未知 */
    private Integer status;

    /** 失败或拦截原因 */
    private String failReason;

    /** 失败错误码（结构化，便于按原因分类处理） */
    private Integer errorCode;

    /** 最晚可发送截止时间，超时未发出直接作废不再重发 */
    private LocalDateTime expireTime;

    /** 后台自动补偿重投次数（覆盖 10 滞留、15 邮件、20/45 查无记录及 40 可重试失败） */
    private Integer requeueCount;

    /** 主动反查供应商送达结果次数 */
    private Integer queryCount;

    /** 下次主动反查时间（阶梯退避） */
    private LocalDateTime nextQueryTime;

    /** 下次后台自动重投时间（低优短信/邮件重试耗尽阶梯退避） */
    private LocalDateTime nextRetryTime;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
