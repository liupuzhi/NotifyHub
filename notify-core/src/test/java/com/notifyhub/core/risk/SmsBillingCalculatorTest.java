package com.notifyhub.core.risk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SmsBillingCalculatorTest {

    private final SmsBillingCalculator calculator = new SmsBillingCalculator(3);

    @Test
    void shouldChargeOneSegmentWhenWithinSingleLimit() {
        assertEquals(1, calculator.estimateSegments("a".repeat(70)));
        assertEquals(1, calculator.estimateSegments("短消息"));
    }

    @Test
    void shouldSplitByUnitLengthWhenExceedingSingleLimit() {
        assertEquals(2, calculator.estimateSegments("a".repeat(71)));
        assertEquals(2, calculator.estimateSegments("a".repeat(134)));
        assertEquals(3, calculator.estimateSegments("a".repeat(135)));
        assertEquals(3, calculator.estimateSegments("a".repeat(201)));
        assertEquals(4, calculator.estimateSegments("a".repeat(202)));
    }

    @Test
    void shouldReturnZeroForNullOrEmptyContent() {
        assertEquals(0, calculator.estimateSegments(null));
        assertEquals(0, calculator.estimateSegments(""));
    }

    @Test
    void shouldCompareAgainstConfiguredLimit() {
        assertFalse(calculator.exceedsLimit(3));
        assertTrue(calculator.exceedsLimit(4));
        assertEquals(3, calculator.getMaxSegments());
    }
}
