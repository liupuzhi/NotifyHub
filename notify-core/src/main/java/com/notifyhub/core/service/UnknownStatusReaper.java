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
 * 「结果未知」消息兜底任务。
 *
 * <p>{@code status=45} 的消息在等待供应商回执；若超过配置时长仍未收到回执，
 * 说明既无法确认送达、也不会再有回调，转为终态失败便于人工介入。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UnknownStatusReaper {

    private static final String TIMEOUT_FAIL_REASON = "超时未收到供应商回执，结果无法确认";

    private final MsgRecordMapper msgRecordMapper;

    /** 45 状态的最长等待时长（秒），超过即转 40 */
    @Value("${notify.status.unknown-timeout-seconds:120}")
    private long unknownTimeoutSeconds;

    /**
     * 周期性将于超时仍未收到回执的 45 消息转为 40。
     */
    @Scheduled(fixedDelayString = "${notify.status.reap-interval-ms:60000}")
    public void reapExpiredUnknown() {
        int reaped = reap();
        if (reaped > 0) {
            log.info("兜底转终态失败 {} 条 45 状态消息", reaped);
        }
    }

    /**
     * 执行一次兜底，返回处理条数。
     */
    public int reap() {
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
                    .set(MsgRecord::getFailReason, TIMEOUT_FAIL_REASON));
            if (affected > 0) {
                reaped++;
                log.warn("超时未收到回执，转终态失败: messageId={}", record.getMessageId());
            }
        }
        return reaped;
    }
}
