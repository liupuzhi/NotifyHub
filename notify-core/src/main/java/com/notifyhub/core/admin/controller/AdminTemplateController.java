package com.notifyhub.core.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.admin.dto.AdminTemplateResp;
import com.notifyhub.core.admin.dto.PageResp;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.Result;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.dto.TemplateCreateReq;
import com.notifyhub.core.model.dto.TemplateUpdateReq;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.service.TemplateService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端消息模板查询与维护接口（写操作薄代理复用 TemplateService，自动触发集群热更新广播）。
 */
@RestController
@RequestMapping("/api/v1/admin/templates")
@RequiredArgsConstructor
public class AdminTemplateController {

    private final MsgTemplateMapper msgTemplateMapper;
    private final TemplateService templateService;

    @GetMapping
    public Result<PageResp<AdminTemplateResp>> listTemplates(
            @RequestParam(value = "channelType", required = false) String channelType,
            @RequestParam(value = "priority", required = false) Integer priority,
            @RequestParam(value = "status", required = false) Integer status,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));

        LambdaQueryWrapper<MsgTemplate> query = Wrappers.lambdaQuery();
        if (StringUtils.hasText(channelType)) {
            query.eq(MsgTemplate::getChannelType, channelType.trim().toUpperCase());
        }
        if (priority != null) {
            query.eq(MsgTemplate::getPriority, priority);
        }
        if (status != null) {
            query.eq(MsgTemplate::getStatus, status);
        }
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            query.and(w -> w.like(MsgTemplate::getTemplateCode, kw)
                    .or().like(MsgTemplate::getContent, kw));
        }
        long total = msgTemplateMapper.selectCount(query);
        long offset = (long) (safePage - 1) * safeSize;
        List<MsgTemplate> rows = total == 0 || offset >= total
                ? List.of()
                : msgTemplateMapper.selectList(query
                        .orderByDesc(MsgTemplate::getUpdateTime)
                        .orderByDesc(MsgTemplate::getId)
                        .last("LIMIT " + offset + ", " + safeSize));
        List<AdminTemplateResp> items = rows.stream()
                .map(AdminTemplateResp::fromEntity)
                .toList();
        return Result.success(PageResp.of(items, total, safePage, safeSize));
    }

    @GetMapping("/{templateCode}")
    public Result<AdminTemplateResp> getTemplate(@PathVariable("templateCode") String templateCode) {
        String code = StringUtils.hasText(templateCode) ? templateCode.trim() : null;
        if (code == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "templateCode不能为空");
        }
        MsgTemplate template = msgTemplateMapper.selectByTemplateCode(code);
        if (template == null) {
            throw new BizException(ErrorCode.TEMPLATE_NOT_FOUND);
        }
        return Result.success(AdminTemplateResp.fromEntity(template));
    }

    @PostMapping
    public Result<AdminTemplateResp> createTemplate(@Valid @RequestBody TemplateCreateReq req) {
        MsgTemplate created = templateService.createTemplate(req);
        return Result.success(AdminTemplateResp.fromEntity(created));
    }

    @PutMapping("/{templateCode}")
    public Result<AdminTemplateResp> updateTemplate(@PathVariable("templateCode") String templateCode,
                                                    @Valid @RequestBody TemplateUpdateReq req) {
        MsgTemplate updated = templateService.updateTemplate(templateCode, req);
        return Result.success(AdminTemplateResp.fromEntity(updated));
    }
}
