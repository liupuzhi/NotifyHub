package com.notifyhub.core.risk;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SensitiveWordFilterTest {

    private SensitiveWordFilter filter;

    @BeforeEach
    void setUp() {
        filter = new SensitiveWordFilter(new ClassPathResource("sensitive-words.txt"));
        filter.loadWords();
    }

    @Test
    void shouldDetectWordInTheMiddleOfText() {
        assertEquals("赌博", filter.firstHit("快来参与赌博活动"));
    }

    @Test
    void shouldDetectLongerWordAndPreferEarliestMatch() {
        assertEquals("代开发票", filter.firstHit("需要代开发票请联系"));
    }

    @Test
    void shouldReturnNullWhenNoWordMatched() {
        assertNull(filter.firstHit("您的登录验证码是 123456"));
        assertFalse(filter.contains("您的登录验证码是 123456"));
    }

    @Test
    void shouldHandleNullAndEmptyText() {
        assertNull(filter.firstHit(null));
        assertNull(filter.firstHit(""));
    }

    @Test
    void shouldNotMatchAcrossUnrelatedCharacters() {
        assertNull(filter.firstHit("赌场"));
        assertNull(filter.firstHit("博彩"));
    }

    @Test
    void shouldMatchRepeatedOccurrencesIndependently() {
        assertTrue(filter.contains("赌博"));
        assertTrue(filter.contains("诈骗"));
        assertEquals("诈骗", filter.firstHit("谨防诈骗"));
    }
}
