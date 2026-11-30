package com.azu.bookkeeper.automation.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.30：坐标级忽略区域。
 *
 * 验证重点是「只排除不误伤」：状态栏 / 页脚 / 越界行必须被丢掉，
 * 但商户标题、金额、标签行一条都不能少；页面尺寸未知时完全不启用。
 */
class OcrPageMaskTest {

    private val width = 1264
    private val height = 2780

    @Test
    fun `真实商户名不能被误伤`() {
        val merchant = OcrLine("聚客互动", 432, 620, 832, 680)
        assertFalse(OcrPageMask.isIgnored(merchant, width, height))
        assertTrue(OcrPageMask.filter(listOf(merchant), width, height).size == 1)
    }

    @Test
    fun `顶部状态栏行被过滤`() {
        // 09:41 这类状态栏时间落在页面最上方 4% 内
        val statusBar = OcrLine("09:41", 1120, 10, 1220, 42)
        assertTrue(OcrPageMask.isIgnored(statusBar, width, height))
    }

    @Test
    fun `底部页脚署名与条款被过滤`() {
        val footer = OcrLine("财付通提供技术支持", 300, 2680, 960, 2720)
        val terms = OcrLine("用户协议 隐私政策", 300, 2730, 960, 2760)
        assertTrue(OcrPageMask.isIgnored(footer, width, height))
        assertTrue(OcrPageMask.isIgnored(terms, width, height))
    }

    @Test
    fun `页面高度未知时完全不启用忽略区域`() {
        // 无坐标 / 裁剪图：按行框推断底部会切掉真实商户，所以宁可不过滤
        val footer = OcrLine("财付通提供技术支持", 300, 2680, 960, 2720)
        assertFalse(OcrPageMask.isIgnored(footer, width, 0))
        assertEquals(1, OcrPageMask.filter(listOf(footer), width, 0).size)
        assertFalse(OcrPageMask.isIgnored(footer, width, 200))
    }

    @Test
    fun `横向越界的噪声行被过滤`() {
        val outOfPage = OcrLine("x", 1300, 900, 1400, 930)
        assertTrue(OcrPageMask.isIgnored(outOfPage, width, height))
    }

    @Test
    fun `过滤后按阅读顺序重建文本`() {
        val lines = listOf(
            OcrLine("Apple Store", 400, 700, 860, 750),
            OcrLine("支付成功", 500, 300, 760, 350),
            OcrLine("用户协议", 300, 2700, 900, 2740)
        )
        val kept = OcrPageMask.filter(lines, width, height)
        assertEquals(2, kept.size)
        assertEquals("支付成功\nApple Store", OcrPageMask.compose(kept))
    }
}
