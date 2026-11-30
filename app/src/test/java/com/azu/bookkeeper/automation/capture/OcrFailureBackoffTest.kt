package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.3.31 P1-3：OCR 连续失败退避。 */
class OcrFailureBackoffTest {

    @Test
    fun `失败次数递增间隔`() {
        assertEquals(15_000L, OcrFailureBackoff.intervalFor(0))
        assertEquals(30_000L, OcrFailureBackoff.intervalFor(1))
        assertEquals(60_000L, OcrFailureBackoff.intervalFor(2))
        assertEquals(120_000L, OcrFailureBackoff.intervalFor(3))
    }

    @Test
    fun `间隔有上限`() {
        assertEquals(120_000L, OcrFailureBackoff.intervalFor(99))
    }

    @Test
    fun `连续三次才通知用户`() {
        assertFalse(OcrFailureBackoff.shouldNotify(2))
        assertTrue(OcrFailureBackoff.shouldNotify(3))
    }

    @Test
    fun `成功后归零且计数封顶`() {
        assertEquals(0, OcrFailureBackoff.onSuccess())
        assertEquals(1, OcrFailureBackoff.onFailure(0))
        assertEquals(3, OcrFailureBackoff.onFailure(3))
    }
}
