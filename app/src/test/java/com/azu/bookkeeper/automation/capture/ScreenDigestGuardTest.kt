package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.28 同屏跳过闸门单测（省电，但不能挡掉换页）。
 */
class ScreenDigestGuardTest {

    @Test
    fun `同屏且在窗口内跳过`() {
        assertTrue(ScreenDigestGuard.shouldSkip(0x1234L, 0x1234L, elapsedMs = 15_000L))
    }

    @Test
    fun `换屏立刻恢复识别`() {
        assertFalse(ScreenDigestGuard.shouldSkip(0x1234L, 0x5678L, elapsedMs = 1_000L))
    }

    @Test
    fun `超过窗口后重扫一次`() {
        assertFalse(
            ScreenDigestGuard.shouldSkip(
                0x1234L, 0x1234L, elapsedMs = ScreenDigestGuard.SAME_SCREEN_SKIP_MS
            )
        )
    }

    @Test
    fun `没有历史指纹时不跳过`() {
        assertFalse(ScreenDigestGuard.shouldSkip(0L, 0x1234L, elapsedMs = 0L))
    }

    @Test
    fun `指纹为 0（统计失败）不跳过`() {
        // 宁可多跑一次 OCR，也不能因为指纹算不出来就永久跳过
        assertFalse(ScreenDigestGuard.shouldSkip(0x1234L, 0L, elapsedMs = 1_000L))
        assertFalse(ScreenDigestGuard.shouldSkip(0L, 0L, elapsedMs = 1_000L))
    }

    @Test
    fun `时钟回拨按刚见过处理`() {
        assertTrue(ScreenDigestGuard.shouldSkip(0x1234L, 0x1234L, elapsedMs = -60_000L))
    }
}
