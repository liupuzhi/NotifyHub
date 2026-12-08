package com.notifyhub.core.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.entity.MsgRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 中间态消息兜底任务，处理两种可能永久悬空的状态。
 *
 * <ul>
 *   <li>{@code 15 发送中}：消费者抢占了发送权但进程崩溃，既可能还没外发、也可能已发但没回写，
 *       结果未知。超过阈值后转 {@code 45 结果未知} 并标记人工介入，避免盲目重投造成重复短信。</li>
 *   <li>{@code 45 结果未知}：等待供应商回执；超过阈值仍无回执则转 {@code 40 终态失败}，
 *       由 15 转来的记录保留人工介入标记。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StuckStatusReaper {

    private static final String UNKNOWN_TIMEOUT_FAIL_REASON = "超时未收到供应商回执，结果无法确认";
    private static final String SENDING_TIMEOUT_FAIL_REASON = "抢占发送权后未完成外发，结果未知，待人工核对";
    private static final int MANUAL_REVIEW_REQUIRED = 1;

    private final MsgRecordMapper msgRecordMapper;

    /** 45 状态的最长等待时长（秒） */
    @Value("${notify.status.unknown-timeout-seconds:120}")
    private long unknownTimeoutSeconds;

    /** 15 状态的最长占用时长（秒），超过说明抢占者已失联 */
    @Value("${notify.status.sending-timeout-seconds:60}")
    private long sendingTimeoutSeconds;

    /**
     * 周期性回收两种中间态。
     */
    @Scheduled(fixedDelayString = "${notify.status.reap-interval-ms:60000}")
    public void reapExpiredStatuses() {
        int marked = markStaleSendingAsUnknown();
        int failed = reapExpiredUnknown();
        if (marked > 0 || failed > 0) {
            log.info("兜底完成：15 状态转结果未知 {} 条，45 状态转失败 {} 条", marked, failed);
        }
    }

    /**
     * 把长期停留在 15 发送中的记录转成 45 结果未知，并标记人工介入。
     *
     * <p>抢占后崩溃的消息可能已外发也可能未外发，无法安全判定，因此不退回 10 直接重投，
     * 而是等待供应商回执确认；无回执时由人工按 messageId 向供应商核对后再决定是否重发。</p>
     */
    public int markStaleSendingAsUnknown() {
        LocalDateTime deadline = LocalDateTime.now().minusSeconds(sendingTimeoutSeconds);
        List<MsgRecord> stuck = msgRecordMapper.selectList(Wrappers.<MsgRecord>lambdaQuery()
                .eq(MsgRecord::getStatus, MsgStatus.SENDING)
                .lt(MsgRecord::getUpdateTime, deadline));
        int marked = 0;
        for (MsgRecord record : stuck) {
            int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .eq(MsgRecord::getId, record.getId())
                    .eq(MsgRecord::getStatus, MsgStatus.SENDING)
                    .set(MsgRecord::getStatus, MsgStatus.UNKNOWN)
                    .set(MsgRecord::getFailReason, SENDING_TIMEOUT_FAIL_REASON)
                    .set(MsgRecord::getManualReview, MANUAL_REVIEW_REQUIRED));
            if (affected > 0) {
                marked++;
                log.error("[ALERT] 15 发送中长时间未回写，转结果未知，待人工核对: messageId={}",
                        record.getMessageId());
            }
        }
        return marked;
    }

    /**
     * 把超时未收到回执的 45 结果未知记录转成 40 终态失败。
     */
    public int reapExpiredUnknown() {
        LocalDateTime deadline = LocalDateTime.now().minusSeconds(unknownTimeoutSeconds);
        List<MsgRecord> expired = msgRecordMapper.selectList(Wrappers.<MsgRecord>lambdaQuery()
                .eq(MsgRecord::getStatus, MsgStatus.UNKNOWN)
                .lt(MsgRecord::getUpdateTime, deadline));
        int reaped = 0;
        for (MsgRecord record : expired) {
            int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .eq(MsgRecord::getId, record.getId())
                    .eq(MsgRecord::getStatus, MsgStatus.UNKNOWN)
                    .set(MsgRecord::getStatus, MsgStatus.FAILED)
                    .set(MsgRecord::getFailReason, UNKNOWN_TIMEOUT_FAIL_REASON));
            if (affected > 0) {
                reaped++;
                log.warn("超时未收到回执，转终态失败: messageId={}", record.getMessageId());
            }
        }
        return reaped;
    }
}
