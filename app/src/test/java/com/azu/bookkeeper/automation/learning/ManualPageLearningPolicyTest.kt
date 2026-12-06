package com.azu.bookkeeper.automation.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualPageLearningPolicyTest {

    private val day = 24L * 60L * 60L * 1000L

    @Test
    fun `首次识屏只累积一次不学习`() {
        val s = ManualPageLearningPolicy.onManualCapture(null, 1_000L)
        assertEquals(1, s.sampleCount)
        assertFalse(s.learned)
    }

    @Test
    fun `连续三次识屏后开始学习`() {
        var s = ManualPageLearningPolicy.onManualCapture(null, 1_000L)
        s = ManualPageLearningPolicy.onManualCapture(s, 2_000L)
        assertFalse(s.learned)
        s = ManualPageLearningPolicy.onManualCapture(s, 3_000L)
        assertTrue(s.learned)
        assertEquals(3, s.sampleCount)
    }

    @Test
    fun `超过七天没有再次识屏会重新累积`() {
        var s = ManualPageLearningPolicy.onManualCapture(null, 1_000L)
        s = ManualPageLearningPolicy.onManualCapture(s, 1_000L + 8 * day)
        assertEquals(1, s.sampleCount)
        assertFalse(s.learned)
    }

    @Test
    fun `学习后不会被重新累积清零`() {
        var s = ManualPageLearningPolicy.onManualCapture(null, 1_000L)
        s = ManualPageLearningPolicy.onManualCapture(s, 2_000L)
        s = ManualPageLearningPolicy.onManualCapture(s, 3_000L)
        assertTrue(s.learned)
        s = ManualPageLearningPolicy.onManualCapture(s, 4_000L + 30 * day)
        // 间隔超过窗口，计数回到 1，但学习开关保持——是否继续自动触发由误报反馈决定
        assertTrue(s.learned)
        assertEquals(1, s.sampleCount)
    }

    @Test
    fun `时钟回拨不产生负数也不清零`() {
        var s = ManualPageLearningPolicy.onManualCapture(null, 10_000L)
        s = ManualPageLearningPolicy.onManualCapture(s, 5_000L)
        assertEquals(2, s.sampleCount)
        assertEquals(5_000L, s.lastSeenAt)
    }
}
