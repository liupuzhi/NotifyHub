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
 *   <li>{@code 15 发送中}：消费者抢占了发送权但进程崩溃，既没外发成功也不会再有消息处理它。
 *       超过阈值后重置回 {@code 10 已受理}，使其状态与「待发送」一致，便于人工或后续补偿重投。</li>
 *   <li>{@code 45 结果未知}：调用供应商超时，等待回执。超过阈值仍无回执则转 {@code 40 终态失败}。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StuckStatusReaper {

    private static final String UNKNOWN_TIMEOUT_FAIL_REASON = "超时未收到供应商回执，结果无法确认";
    private static final String SENDING_TIMEOUT_FAIL_REASON = "抢占发送权后未完成外发，已重置为待发送";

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
        int reverted = revertStuckSending();
        int failed = reapExpiredUnknown();
        if (reverted > 0 || failed > 0) {
            log.info("兜底完成：15 状态重置 {} 条，45 状态转失败 {} 条", reverted, failed);
        }
    }

    /**
     * 把长期停留在 15 发送中的记录退回 10 已受理。
     */
    public int revertStuckSending() {
        LocalDateTime deadline = LocalDateTime.now().minusSeconds(sendingTimeoutSeconds);
        List<MsgRecord> stuck = msgRecordMapper.selectList(Wrappers.<MsgRecord>lambdaQuery()
                .eq(MsgRecord::getStatus, MsgStatus.SENDING)
                .lt(MsgRecord::getUpdateTime, deadline));
        int reverted = 0;
        for (MsgRecord record : stuck) {
            int affected = msgRecordMapper.update(null, Wrappers.<MsgRecord>lambdaUpdate()
                    .eq(MsgRecord::getId, record.getId())
                    .eq(MsgRecord::getStatus, MsgStatus.SENDING)
                    .set(MsgRecord::getStatus, MsgStatus.ACCEPTED)
                    .set(MsgRecord::getFailReason, SENDING_TIMEOUT_FAIL_REASON));
            if (affected > 0) {
                reverted++;
                log.warn("发送权长期未释放，重置为待发送: messageId={}", record.getMessageId());
            }
        }
        return reverted;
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
