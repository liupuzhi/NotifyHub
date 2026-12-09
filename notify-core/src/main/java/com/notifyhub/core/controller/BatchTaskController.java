package com.notifyhub.core.controller;

import com.notifyhub.core.common.Result;
import com.notifyhub.core.model.dto.BatchTaskCancelResp;
import com.notifyhub.core.model.dto.BatchTaskSubmitResp;
import com.notifyhub.core.service.BatchTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 大流量人群包群发任务接口。
 */
@RestController
@RequestMapping("/api/v1/tasks")
@RequiredArgsConstructor
public class BatchTaskController {

    private final BatchTaskService batchTaskService;

    /**
     * 提交大流量人群包流式分片群发任务，立即返回 taskId。
     */
    @PostMapping("/batch-send")
    public Result<BatchTaskSubmitResp> submitBatchSend(
            @RequestParam("file") MultipartFile file,
            @RequestParam("templateCode") String templateCode) {
        return Result.success(batchTaskService.submitBatchSend(file, templateCode));
    }

    /**
     * 秒级撤回群发任务，写入 Redis 撤回标记并广播刷新全集群本地缓存。
     */
    @PostMapping("/{taskId}/cancel")
    public Result<BatchTaskCancelResp> cancelTask(@PathVariable("taskId") String taskId) {
        return Result.success(batchTaskService.cancelTask(taskId));
    }
}
