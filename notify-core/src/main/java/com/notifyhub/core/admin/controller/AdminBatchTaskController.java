package com.notifyhub.core.admin.controller;

import com.notifyhub.core.admin.dto.AdminBatchTaskResp;
import com.notifyhub.core.admin.dto.PageResp;
import com.notifyhub.core.admin.service.AdminBatchTaskService;
import com.notifyhub.core.common.Result;
import com.notifyhub.core.model.dto.BatchTaskCancelResp;
import com.notifyhub.core.model.dto.BatchTaskSubmitResp;
import com.notifyhub.core.service.BatchTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 管理端群发任务列表、双阶段收敛详情、提交与秒级撤回接口。
 */
@RestController
@RequestMapping("/api/v1/admin/tasks")
@RequiredArgsConstructor
public class AdminBatchTaskController {

    private final AdminBatchTaskService adminBatchTaskService;
    private final BatchTaskService batchTaskService;

    @GetMapping
    public Result<PageResp<AdminBatchTaskResp>> listTasks(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "templateCode", required = false) String templateCode,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        return Result.success(adminBatchTaskService.listTasks(status, templateCode, keyword, page, size));
    }

    @GetMapping("/{taskId}")
    public Result<AdminBatchTaskResp> getTask(@PathVariable("taskId") String taskId) {
        return Result.success(adminBatchTaskService.getTaskDetail(taskId));
    }

    @PostMapping("/batch-send")
    public Result<BatchTaskSubmitResp> submitBatchSend(
            @RequestParam("file") MultipartFile file,
            @RequestParam("templateCode") String templateCode) {
        return Result.success(batchTaskService.submitBatchSend(file, templateCode));
    }

    @PostMapping("/{taskId}/cancel")
    public Result<BatchTaskCancelResp> cancelTask(@PathVariable("taskId") String taskId) {
        return Result.success(batchTaskService.cancelTask(taskId));
    }
}
