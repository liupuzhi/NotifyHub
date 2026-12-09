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
 * 消息模板实体，对应表 msg_template。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("msg_template")
public class MsgTemplate {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 模板唯一编码 */
    private String templateCode;

    /** 渠道类型: SMS / EMAIL */
    private String channelType;

    /** 优先级: 1-高优 2-低优 */
    private Integer priority;

    /** 消息有效发送时长（秒），超时未发出直接作废不再补发；为空按渠道/优先级取默认值 */
    private Integer ttlSeconds;

    /** 模板正文，支持 ${key} 占位符 */
    private String content;

    /** 状态: 1-启用 0-停用 */
    private Integer status;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
