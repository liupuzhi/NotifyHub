package com.notifyhub.core.admin.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.admin.dto.AdminReconcileResp;
import com.notifyhub.core.admin.dto.PageResp;
import com.notifyhub.core.admin.service.AdminBatchTaskService;
import com.notifyhub.core.common.Result;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.dto.MessageSendReq;
import com.notifyhub.core.model.dto.MessageSendResp;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.service.DeliveryReconciler;
import com.notifyhub.core.service.MessageService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端发信调试、多条件流水检索与单条手动主动对账接口。
 */
@RestController
@RequestMapping("/api/v1/admin/messages")
@RequiredArgsConstructor
public class AdminMessageController {

    private final MessageService messageService;
    private final MsgRecordMapper msgRecordMapper;
    private final DeliveryReconciler deliveryReconciler;

    @PostMapping("/send")
    public Result<MessageSendResp> sendMessage(@Valid @RequestBody MessageSendReq req) {
        return Result.success(messageService.sendMessage(req));
    }

    @GetMapping
    public Result<PageResp<MsgRecord>> listMessages(
            @RequestParam(value = "messageId", required = false) String messageId,
            @RequestParam(value = "bizId", required = false) String bizId,
            @RequestParam(value = "taskIdPrefix", required = false) String taskIdPrefix,
            @RequestParam(value = "receiver", required = false) String receiver,
            @RequestParam(value = "templateCode", required = false) String templateCode,
            @RequestParam(value = "channelType", required = false) String channelType,
            @RequestParam(value = "priority", required = false) Integer priority,
            @RequestParam(value = "status", required = false) Integer status,
            @RequestParam(value = "vendorCode", required = false) String vendorCode,
            @RequestParam(value = "startTime", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startTime,
            @RequestParam(value = "endTime", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endTime,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));

        boolean hasPointKey = StringUtils.hasText(messageId)
                || StringUtils.hasText(bizId)
                || StringUtils.hasText(taskIdPrefix);

        // ADR-0004 大表查询护栏：非精确单查/任务下钻且未指定开始时间时，默认限定近 24 小时
        LocalDateTime effectiveStartTime = startTime;
        if (effectiveStartTime == null && !hasPointKey) {
            LocalDateTime dbNow = msgRecordMapper.selectDbNow();
            effectiveStartTime = (dbNow != null ? dbNow : LocalDateTime.now()).minusHours(24);
        }

        LambdaQueryWrapper<MsgRecord> query = Wrappers.lambdaQuery();
        if (StringUtils.hasText(messageId)) {
            query.eq(MsgRecord::getMessageId, messageId.trim());
        }
        if (StringUtils.hasText(bizId)) {
            query.eq(MsgRecord::getBizId, bizId.trim());
        }
        if (StringUtils.hasText(taskIdPrefix)) {
            String rawPrefix = taskIdPrefix.trim();
            String prefix = rawPrefix.endsWith("_") ? rawPrefix : rawPrefix + "_";
            query.apply("biz_id LIKE CONCAT({0}, '%') ESCAPE '!'",
                    AdminBatchTaskService.escapeLikePrefix(prefix));
        }
        if (StringUtils.hasText(receiver)) {
            query.eq(MsgRecord::getReceiver, receiver.trim());
        }
        if (StringUtils.hasText(templateCode)) {
            query.eq(MsgRecord::getTemplateCode, templateCode.trim());
        }
        if (StringUtils.hasText(channelType)) {
            query.eq(MsgRecord::getChannelType, channelType.trim().toUpperCase());
        }
        if (priority != null) {
            query.eq(MsgRecord::getPriority, priority);
        }
        if (status != null) {
            query.eq(MsgRecord::getStatus, status);
        }
        if (StringUtils.hasText(vendorCode)) {
            query.eq(MsgRecord::getVendorCode, vendorCode.trim().toUpperCase());
        }
        if (effectiveStartTime != null) {
            query.ge(MsgRecord::getCreateTime, effectiveStartTime);
        }
        if (endTime != null) {
            query.le(MsgRecord::getCreateTime, endTime);
        }
        long total = msgRecordMapper.selectCount(query);
        long offset = (long) (safePage - 1) * safeSize;
        List<MsgRecord> rows = total == 0 || offset >= total
                ? List.of()
                : msgRecordMapper.selectList(query
                        .orderByDesc(MsgRecord::getCreateTime)
                        .orderByDesc(MsgRecord::getId)
                        .last("LIMIT " + offset + ", " + safeSize));
        return Result.success(PageResp.of(rows, total, safePage, safeSize));
    }

    @GetMapping("/{messageId}")
    public Result<MsgRecord> getMessage(@PathVariable("messageId") String messageId) {
        return Result.success(messageService.getMessageById(messageId));
    }

    @PostMapping("/{messageId}/reconcile")
    public Result<AdminReconcileResp> reconcileMessage(@PathVariable("messageId") String messageId) {
        DeliveryReconciler.SingleReconcileOutcome outcome = deliveryReconciler.reconcileSingle(messageId);
        return Result.success(AdminReconcileResp.builder()
                .messageId(outcome.record() != null ? outcome.record().getMessageId() : messageId)
                .previousStatus(outcome.previousStatus())
                .currentStatus(outcome.currentStatus())
                .vendorQueryStatus(outcome.vendorQueryStatus())
                .updated(outcome.updated())
                .record(outcome.record())
                .build());
    }
}
