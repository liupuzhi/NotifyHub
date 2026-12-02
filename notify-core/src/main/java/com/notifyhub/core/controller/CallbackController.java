package com.notifyhub.core.controller;

import com.notifyhub.core.common.Result;
import com.notifyhub.core.model.dto.SmsCallbackReq;
import com.notifyhub.core.service.CallbackService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 外部渠道异步回执接收接口。
 */
@RestController
@RequestMapping("/api/v1/callback")
@RequiredArgsConstructor
public class CallbackController {

    private final CallbackService callbackService;

    /**
     * 接收外部短信供应商异步推送的送达结果回执。
     */
    @PostMapping("/sms")
    public Result<Void> smsCallback(@Valid @RequestBody SmsCallbackReq req) {
        callbackService.handleSmsCallback(req);
        return Result.success();
    }
}
