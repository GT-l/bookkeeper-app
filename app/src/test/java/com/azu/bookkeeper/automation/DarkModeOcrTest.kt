package com.azu.bookkeeper.automation

import com.azu.bookkeeper.automation.ocr.DarkModeOcr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkModeOcrTest {
    @Test
    fun `深色均值阈值只触发暗背景`() {
        assertTrue(DarkModeOcr.shouldInvert(45))
        assertTrue(DarkModeOcr.shouldInvert(87))
        assertFalse(DarkModeOcr.shouldInvert(115))
        assertFalse(DarkModeOcr.shouldInvert(230))
    }

    @Test
    fun `深底映射白亮字与彩色字映射黑且边缘单调`() {
        assertEquals(255, DarkModeOcr.mapDarkLuminanceToGray(30))
        assertEquals(255, DarkModeOcr.mapDarkLuminanceToGray(45))
        assertEquals(0, DarkModeOcr.mapDarkLuminanceToGray(138))
        assertEquals(0, DarkModeOcr.mapDarkLuminanceToGray(240))
        // 亮度 110 的红色字落在斜坡深处，输出接近纯黑
        assertTrue(DarkModeOcr.mapDarkLuminanceToGray(110) < 50)
        var prev = 256
        for (lum in 45..120) {
            val v = DarkModeOcr.mapDarkLuminanceToGray(lum)
            assertTrue(v < prev)
            prev = v
        }
    }
}
