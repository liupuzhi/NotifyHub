package com.notifyhub.core.controller;

import com.notifyhub.core.common.Result;
import com.notifyhub.core.model.dto.BlacklistAddReq;
import com.notifyhub.core.model.dto.BlacklistResp;
import com.notifyhub.core.service.BlacklistService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 渠道级黑名单管理接口。
 */
@RestController
@RequestMapping("/api/v1/blacklist")
@RequiredArgsConstructor
public class BlacklistController {

    private final BlacklistService blacklistService;

    /**
     * 拉黑接收人，将其加入对应渠道的 Redis Set 黑名单（默认 SMS）。
     */
    @PostMapping
    public Result<BlacklistResp> addToBlacklist(@Valid @RequestBody BlacklistAddReq req) {
        return Result.success(blacklistService.addToBlacklist(req));
    }

    /**
     * 解封接收人，将其从对应渠道的 Redis Set 黑名单中移除（默认 SMS）。
     */
    @DeleteMapping
    public Result<BlacklistResp> removeFromBlacklist(
            @RequestParam("receiver") String receiver,
            @RequestParam(value = "channelType", required = false) String channelType) {
        return Result.success(blacklistService.removeFromBlacklist(receiver, channelType));
    }
}
