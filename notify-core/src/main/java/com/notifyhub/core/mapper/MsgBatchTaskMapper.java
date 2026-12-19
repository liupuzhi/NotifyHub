package com.notifyhub.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.notifyhub.core.model.entity.MsgBatchTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 群发任务元数据表（msg_batch_task）数据访问层。
 */
@Mapper
public interface MsgBatchTaskMapper extends BaseMapper<MsgBatchTask> {

    default MsgBatchTask selectByTaskId(String taskId) {
        return selectOne(Wrappers.<MsgBatchTask>lambdaQuery()
                .eq(MsgBatchTask::getTaskId, taskId));
    }

    @Update("""
            UPDATE msg_batch_task
            SET status = CASE WHEN status = 'CANCELLED' THEN 'CANCELLED' ELSE #{status} END,
                total_lines = #{totalLines},
                valid_count = #{validCount},
                invalid_count = #{invalidCount},
                blacklisted_count = #{blacklistedCount},
                dispatched_batches = #{dispatchedBatches},
                dispatched_items = #{dispatchedItems},
                fail_reason = #{failReason},
                cancelled_at = CASE WHEN #{status} = 'CANCELLED' AND cancelled_at IS NULL THEN NOW() ELSE cancelled_at END,
                update_time = NOW()
            WHERE task_id = #{taskId}
            """)
    int updateTaskSnapshot(
            @Param("taskId") String taskId,
            @Param("status") String status,
            @Param("totalLines") long totalLines,
            @Param("validCount") long validCount,
            @Param("invalidCount") long invalidCount,
            @Param("blacklistedCount") long blacklistedCount,
            @Param("dispatchedBatches") int dispatchedBatches,
            @Param("dispatchedItems") long dispatchedItems,
            @Param("failReason") String failReason);

    @Update("""
            UPDATE msg_batch_task
            SET status = 'CANCELLED',
                cancelled_at = COALESCE(cancelled_at, #{cancelledAt}),
                update_time = NOW()
            WHERE task_id = #{taskId}
            """)
    int markCancelled(@Param("taskId") String taskId, @Param("cancelledAt") LocalDateTime cancelledAt);
}
