package com.notifyhub.core.model.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 修改或启停消息模板请求参数（传入非空字段即更新）。
 */
@Data
public class TemplateUpdateReq {

    /** 渠道类型: SMS / EMAIL */
    @Pattern(regexp = "^(SMS|EMAIL)$", message = "channelType仅支持SMS或EMAIL")
    private String channelType;

    /** 优先级: 1-高优 2-低优 */
    @Min(value = 1, message = "priority仅支持1(高优)或2(低优)")
    @Max(value = 2, message = "priority仅支持1(高优)或2(低优)")
    private Integer priority;

    /** 模板正文，支持 ${key} 占位符 */
    @Pattern(regexp = ".*\\S.*", message = "content不能为空白")
    @Size(max = 512, message = "content长度不能超过512")
    private String content;

    /** 状态: 1-启用 0-停用 */
    @Min(value = 0, message = "status仅支持0(停用)或1(启用)")
    @Max(value = 1, message = "status仅支持0(停用)或1(启用)")
    private Integer status;

    /** 消息有效发送时长（秒，可选，最小 1 秒） */
    @Min(value = 1, message = "ttlSeconds必须大于0")
    private Integer ttlSeconds;
}
