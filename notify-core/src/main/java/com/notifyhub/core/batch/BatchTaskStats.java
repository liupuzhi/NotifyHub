package com.notifyhub.core.batch;

import lombok.Getter;

/**
 * 单次人群包流式分片过程的累计统计计数（仅保留原始计数，内存 O(1)）。
 */
@Getter
public class BatchTaskStats {

    private long totalLines;
    private long validCount;
    private long invalidCount;
    private long blacklistedCount;
    private long dispatchedBatches;
    private long dispatchedItems;

    public void incrementTotalLines() {
        this.totalLines++;
    }

    public void incrementInvalid() {
        this.invalidCount++;
    }

    public void addBlacklisted(long count) {
        this.blacklistedCount += count;
    }

    public void addValid(long count) {
        this.validCount += count;
    }

    public void recordDispatchedBatch(int itemCount) {
        this.dispatchedBatches++;
        this.dispatchedItems += itemCount;
    }
}
