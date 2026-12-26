package com.azu.bookkeeper.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureLogBoundsTest {
    @Test fun preservesCompleteRecentLinesAndUtf8Boundaries() {
        val data = listOf("first", "甲", "B")
        assertEquals("甲\nB\n", CaptureLog.boundedText(data, 6))
        assertEquals("B\n", CaptureLog.boundedText(data, 5))
        assertEquals("", CaptureLog.boundedText(data, 1))
        assertEquals("", CaptureLog.boundedText(emptyList(), 100))
    }
}
