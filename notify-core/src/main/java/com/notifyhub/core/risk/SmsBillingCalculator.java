package com.notifyhub.core.risk;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 短信拆分计费条数预估器。
 *
 * <p>保守口径：正文不超过 70 字符按 1 条计费，超出后按 67 字符/条向上取整。</p>
 */
@Component
public class SmsBillingCalculator {

    /** 单条短信最大字符数 */
    static final int SINGLE_SEGMENT_MAX_LENGTH = 70;

    /** 长短信拆分的单位字符数 */
    static final int MULTI_SEGMENT_UNIT_LENGTH = 67;

    private final int maxSegments;

    public SmsBillingCalculator(@Value("${notify.sms.max-segments:3}") int maxSegments) {
        this.maxSegments = maxSegments;
    }

    /**
     * 预估正文对应的计费条数。
     */
    public int estimateSegments(String content) {
        if (content == null || content.isEmpty()) {
            return 0;
        }
        int length = content.length();
        if (length <= SINGLE_SEGMENT_MAX_LENGTH) {
            return 1;
        }
        return (int) Math.ceil((double) length / MULTI_SEGMENT_UNIT_LENGTH);
    }

    /**
     * 判断预估条数是否超过配置上限。
     */
    public boolean exceedsLimit(int segments) {
        return segments > maxSegments;
    }

    public int getMaxSegments() {
        return maxSegments;
    }

    public int getSingleSegmentMaxLength() {
        return SINGLE_SEGMENT_MAX_LENGTH;
    }

    public int getMultiSegmentUnitLength() {
        return MULTI_SEGMENT_UNIT_LENGTH;
    }
}
