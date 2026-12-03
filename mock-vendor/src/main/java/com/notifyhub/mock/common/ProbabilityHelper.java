package com.notifyhub.mock.common;

import java.util.function.DoubleSupplier;

/**
 * 概率触发判定辅助工具。
 */
public final class ProbabilityHelper {

    private ProbabilityHelper() {
    }

    /**
     * 判断给定概率 [0.0, 1.0] 是否命中。
     */
    public static boolean shouldTrigger(double rate, DoubleSupplier randomSupplier) {
        if (rate <= 0.0) {
            return false;
        }
        if (rate >= 1.0) {
            return true;
        }
        return randomSupplier.getAsDouble() < rate;
    }
}
