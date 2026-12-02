package com.notifyhub.core.controller;

import com.notifyhub.core.common.Result;
import com.notifyhub.core.model.dto.MessageSendReq;
import com.notifyhub.core.model.dto.MessageSendResp;
import com.notifyhub.core.model.entity.MsgRecord;
import com.notifyhub.core.service.MessageService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 消息发送与查询接口。
 */
@RestController
@RequestMapping("/api/v1/messages")
@RequiredArgsConstructor
public class MessageController {

    private final MessageService messageService;

    /**
     * 统一消息发送入口（V1 同步直连版）。
     */
    @PostMapping("/send")
    public Result<MessageSendResp> sendMessage(@Valid @RequestBody MessageSendReq req) {
        return Result.success(messageService.sendMessage(req));
    }

    /**
     * 客服按消息 ID 查单接口。
     */
    @GetMapping("/{messageId}")
    public Result<MsgRecord> getMessage(@PathVariable String messageId) {
        return Result.success(messageService.getMessageById(messageId));
    }
}
