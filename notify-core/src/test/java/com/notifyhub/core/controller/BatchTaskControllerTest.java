package com.notifyhub.core.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notifyhub.core.batch.BatchTaskStateStore;
import com.notifyhub.core.batch.BatchTaskStatus;
import com.notifyhub.core.batch.TaskCancelChecker;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.mapper.MsgTemplateMapper;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.service.TemplateCacheService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 群发任务接口集成测试（真实 MySQL + 真实 Redis + 真实 RocketMQ）。
 *
 * <p>不使用 {@code @Transactional}，确保后台线程能读到已提交的模板数据，
 * 并在 {@code @AfterEach} 清理测试模板与 Redis 键。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class BatchTaskControllerTest {

    private static final Pattern TASK_ID_PATTERN = Pattern.compile("TASK_[0-9a-f]{32}");
    private static final String TEST_TPL_CODE = "SMS_BATCH_IT_TPL";
    private static final String TEST_DISABLED_TPL = "SMS_BATCH_IT_DISABLED";
    private static final String TEST_EMAIL_TPL = "EMAIL_BATCH_IT_TPL";
    private static final String TEST_BLACKLISTED_MOBILE = "13999990002";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MsgTemplateMapper msgTemplateMapper;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private BatchTaskStateStore batchTaskStateStore;

    @Autowired
    private TaskCancelChecker taskCancelChecker;

    @Autowired
    private TemplateCacheService templateCacheService;

    private final List<String> createdTaskIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        cleanup();
        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode(TEST_TPL_CODE)
                .channelType("SMS")
                .priority(2)
                .content("大促通知：${name}，专属优惠码${code}")
                .status(1)
                .build());
        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode(TEST_DISABLED_TPL)
                .channelType("SMS")
                .priority(2)
                .content("停用群发模板")
                .status(0)
                .build());
        msgTemplateMapper.insert(MsgTemplate.builder()
                .templateCode(TEST_EMAIL_TPL)
                .channelType("EMAIL")
                .priority(2)
                .content("邮件群发模板")
                .status(1)
                .build());
    }

    @AfterEach
    void tearDown() {
        cleanup();
    }

    private void cleanup() {
        msgTemplateMapper.delete(Wrappers.<MsgTemplate>lambdaQuery()
                .in(MsgTemplate::getTemplateCode, TEST_TPL_CODE, TEST_DISABLED_TPL, TEST_EMAIL_TPL));
        templateCacheService.evictAllLayers(
                TEST_TPL_CODE, TEST_DISABLED_TPL, TEST_EMAIL_TPL, "NOT_EXIST_BATCH_TPL");
        stringRedisTemplate.opsForSet().remove(RedisKeys.blacklistKey("SMS"), TEST_BLACKLISTED_MOBILE);
        for (String taskId : createdTaskIds) {
            stringRedisTemplate.delete(RedisKeys.taskStatusKey(taskId));
            stringRedisTemplate.delete(RedisKeys.taskCancelKey(taskId));
            taskCancelChecker.evictLocal(taskId);
        }
        createdTaskIds.clear();
    }

    @Test
    void shouldAcceptBatchSendFilterBlacklistAndDispatchChunksToRocketMq() throws Exception {
        stringRedisTemplate.opsForSet().add(RedisKeys.blacklistKey("SMS"), TEST_BLACKLISTED_MOBILE);

        // 构造 602 行有效 + 1 行黑名单 + 2 行非法（1 格式错误 + 1 敏感词）= 605 行数据，验证 500 条分片产生 2 个批次
        StringBuilder csv = new StringBuilder("receiver,name,code\n");
        csv.append(TEST_BLACKLISTED_MOBILE).append(",黑名单,B001\n");
        csv.append("not-a-phone,非法,B002\n");
        csv.append("13800138999,赌博推广,B003\n");
        for (int i = 0; i < 602; i++) {
            csv.append(String.format("1380013%04d,用户%d,C%04d%n", i, i, i));
        }

        MockMultipartFile file = new MockMultipartFile(
                "file", "crowd.csv", "text/csv", csv.toString().getBytes(StandardCharsets.UTF_8));

        MvcResult result = mockMvc.perform(multipart("/api/v1/tasks/batch-send")
                        .file(file)
                        .param("templateCode", TEST_TPL_CODE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.taskId").isNotEmpty())
                .andExpect(jsonPath("$.data.templateCode").value(TEST_TPL_CODE))
                .andExpect(jsonPath("$.data.status").value(BatchTaskStatus.RUNNING.name()))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        String taskId = root.path("data").path("taskId").asText();
        createdTaskIds.add(taskId);
        assertTrue(TASK_ID_PATTERN.matcher(taskId).matches());

        Map<String, String> state = awaitTerminalState(taskId, 15_000);
        assertNotNull(state);
        assertEquals(BatchTaskStatus.COMPLETED.name(), state.get(BatchTaskStateStore.FIELD_STATUS));
        assertEquals("605", state.get(BatchTaskStateStore.FIELD_TOTAL_LINES));
        assertEquals("602", state.get(BatchTaskStateStore.FIELD_VALID_COUNT));
        assertEquals("2", state.get(BatchTaskStateStore.FIELD_INVALID_COUNT));
        assertEquals("1", state.get(BatchTaskStateStore.FIELD_BLACKLISTED_COUNT));
        assertEquals("2", state.get(BatchTaskStateStore.FIELD_DISPATCHED_BATCHES));
        assertEquals("602", state.get(BatchTaskStateStore.FIELD_DISPATCHED_ITEMS));
    }

    @Test
    void shouldRejectInvalidUploadAndTemplateRequests() throws Exception {
        MockMultipartFile emptyFile = new MockMultipartFile("file", "empty.csv", "text/csv", new byte[0]);
        MockMultipartFile validFile = new MockMultipartFile(
                "file", "users.csv", "text/csv", "13800138000\n".getBytes(StandardCharsets.UTF_8));

        // 缺少 file 部分
        mockMvc.perform(multipart("/api/v1/tasks/batch-send")
                        .param("templateCode", TEST_TPL_CODE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        // 空文件
        mockMvc.perform(multipart("/api/v1/tasks/batch-send")
                        .file(emptyFile)
                        .param("templateCode", TEST_TPL_CODE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        // 模板不存在
        mockMvc.perform(multipart("/api/v1/tasks/batch-send")
                        .file(validFile)
                        .param("templateCode", "NOT_EXIST_BATCH_TPL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_NOT_FOUND.getCode()));

        // 模板已停用
        mockMvc.perform(multipart("/api/v1/tasks/batch-send")
                        .file(validFile)
                        .param("templateCode", TEST_DISABLED_TPL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.TEMPLATE_DISABLED.getCode()));

        // 非 SMS 模板
        mockMvc.perform(multipart("/api/v1/tasks/batch-send")
                        .file(validFile)
                        .param("templateCode", TEST_EMAIL_TPL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
    }

    @Test
    void shouldCancelBatchTaskWriteRedisFlagRefreshLocalCacheAndSupportIdempotency() throws Exception {
        String csv = "receiver,name,code\n13800138000,测试用户,C001\n";
        MockMultipartFile file = new MockMultipartFile(
                "file", "cancel-test.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        MvcResult submitResult = mockMvc.perform(multipart("/api/v1/tasks/batch-send")
                        .file(file)
                        .param("templateCode", TEST_TPL_CODE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andReturn();

        String taskId = objectMapper.readTree(submitResult.getResponse().getContentAsString())
                .path("data").path("taskId").asText();
        createdTaskIds.add(taskId);

        // 等待后台流式投递完成，模拟「分片已入队但消费者仍在消费」的场景
        awaitTerminalState(taskId, 10_000);

        // 首次撤回：写 Redis 撤回键 + 刷新本地 Caffeine + 广播 MSG_TASK_CANCEL_TOPIC + 状态切 CANCELLED
        mockMvc.perform(post("/api/v1/tasks/{taskId}/cancel", taskId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.taskId").value(taskId))
                .andExpect(jsonPath("$.data.status").value(BatchTaskStatus.CANCELLED.name()))
                .andExpect(jsonPath("$.data.alreadyCancelled").value(false))
                .andExpect(jsonPath("$.data.broadcastSent").value(true))
                .andExpect(jsonPath("$.data.cancelledAt").isNotEmpty());

        String cancelKey = RedisKeys.taskCancelKey(taskId);
        assertEquals(TaskCancelChecker.CANCEL_FLAG_VALUE, stringRedisTemplate.opsForValue().get(cancelKey));
        Long ttlSeconds = stringRedisTemplate.getExpire(cancelKey);
        assertNotNull(ttlSeconds);
        assertTrue(ttlSeconds > 86_000 && ttlSeconds <= 86_400, "撤回标记 TTL 应为 86400 秒，实际: " + ttlSeconds);
        assertTrue(taskCancelChecker.isCancelledLocally(taskId), "本节点 Caffeine 撤回集合应立即刷新");
        assertEquals(BatchTaskStatus.CANCELLED.name(),
                batchTaskStateStore.getState(taskId).get(BatchTaskStateStore.FIELD_STATUS));

        // 重复撤回幂等返回 alreadyCancelled=true
        mockMvc.perform(post("/api/v1/tasks/{taskId}/cancel", taskId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.SUCCESS.getCode()))
                .andExpect(jsonPath("$.data.status").value(BatchTaskStatus.CANCELLED.name()))
                .andExpect(jsonPath("$.data.alreadyCancelled").value(true))
                .andExpect(jsonPath("$.data.broadcastSent").value(true));
    }

    @Test
    void shouldRejectCancelForUnknownOrBlankTaskId() throws Exception {
        mockMvc.perform(post("/api/v1/tasks/{taskId}/cancel", "TASK_DOES_NOT_EXIST_999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.TASK_NOT_FOUND.getCode()));

        mockMvc.perform(post("/api/v1/tasks/{taskId}/cancel", "   "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
    }

    private Map<String, String> awaitTerminalState(String taskId, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Map<String, String> state = batchTaskStateStore.getState(taskId);
            String status = state.get(BatchTaskStateStore.FIELD_STATUS);
            if (status != null && !BatchTaskStatus.RUNNING.name().equals(status)) {
                return state;
            }
            Thread.sleep(50);
        }
        return batchTaskStateStore.getState(taskId);
    }
}
