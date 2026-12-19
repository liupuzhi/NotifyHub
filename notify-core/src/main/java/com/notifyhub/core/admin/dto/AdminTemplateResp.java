package com.notifyhub.core.admin.dto;

import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.service.TemplateRenderer;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端消息模板响应（附带提取的 ${key} 占位符列表）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminTemplateResp {

    private Long id;
    private String templateCode;
    private String channelType;
    private Integer priority;
    private Integer ttlSeconds;
    private String content;
    private Integer status;
    private List<String> placeholders;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public static AdminTemplateResp fromEntity(MsgTemplate entity) {
        return AdminTemplateResp.builder()
                .id(entity.getId())
                .templateCode(entity.getTemplateCode())
                .channelType(entity.getChannelType())
                .priority(entity.getPriority())
                .ttlSeconds(entity.getTtlSeconds())
                .content(entity.getContent())
                .status(entity.getStatus())
                .placeholders(TemplateRenderer.extractPlaceholders(entity.getContent()))
                .createTime(entity.getCreateTime())
                .updateTime(entity.getUpdateTime())
                .build();
    }
}
