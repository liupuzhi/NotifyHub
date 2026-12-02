package com.notifyhub.core.controller;

import com.notifyhub.core.common.Result;
import com.notifyhub.core.model.dto.TemplateCreateReq;
import com.notifyhub.core.model.dto.TemplateUpdateReq;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.service.TemplateService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 消息模板管理接口。
 */
@RestController
@RequestMapping("/api/v1/templates")
@RequiredArgsConstructor
public class TemplateController {

    private final TemplateService templateService;

    /**
     * 新增消息模板。
     */
    @PostMapping
    public Result<MsgTemplate> createTemplate(@Valid @RequestBody TemplateCreateReq req) {
        return Result.success(templateService.createTemplate(req));
    }

    /**
     * 修改或启停消息模板。
     */
    @PutMapping("/{templateCode}")
    public Result<MsgTemplate> updateTemplate(@PathVariable String templateCode,
                                              @Valid @RequestBody TemplateUpdateReq req) {
        return Result.success(templateService.updateTemplate(templateCode, req));
    }
}
