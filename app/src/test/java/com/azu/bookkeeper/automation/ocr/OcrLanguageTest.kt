package com.azu.bookkeeper.automation.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.28 中英双语识别取舍规则单测。
 *
 * 两条底线：
 * 1. **纯中文页面绝不能触发第二次识别**（否则每笔账都多付一次推理时间）；
 * 2. 英文模型不能因为「读得多」就把中文页面的结果顶掉。
 */
class OcrLanguageTest {

    @Test
    fun `正常中文账单不补跑英文模型`() {
        val page = "支付成功\n-21.60\n聚客互动\n支付方式 零钱"
        assertFalse(OcrLanguage.shouldTryLatin(page))
    }

    @Test
    fun `英文小票补跑英文模型`() {
        val page = "Payment successful\n-21.60\nApple Store\nPayee: Apple"
        assertTrue(OcrLanguage.shouldTryLatin(page))
    }

    @Test
    fun `中文模型整页失手（0 字）时再试一次`() {
        assertTrue(OcrLanguage.shouldTryLatin(""))
        assertTrue(OcrLanguage.shouldTryLatin("   "))
    }

    @Test
    fun `纯中文页面不补跑英文模型`() {
        val page = "支付成功 喜茶 消费 28 元 支付方式 零钱 交易单号"
        assertFalse(OcrLanguage.shouldTryLatin(page))
    }

    @Test
    fun `中英混排页即使汉字很多也要补跑英文模型`() {
        // 「支付成功 / Apple Store」这类页面，中文模型常把英文商户名读散，
        // 只有补跑拉丁模型才能在行级把它修回来
        val page = "支付成功 喜茶 HEYTEA 消费 28 元 支付方式 零钱 交易单号"
        assertTrue(OcrLanguage.shouldTryLatin(page))
    }

    @Test
    fun `拉丁字母太少不值得补跑`() {
        assertFalse(OcrLanguage.shouldTryLatin("支付成功 A 店 消费 28 元 支付方式 零钱"))
    }

    @Test
    fun `英文结果字符更多时采用英文结果`() {
        assertTrue(OcrLanguage.preferLatin("Ap le S ore", "Apple Store 国贸店"))
    }

    @Test
    fun `英文结果更差时保留中文结果`() {
        assertFalse(OcrLanguage.preferLatin("Apple Store", "Ap le"))
        assertFalse(OcrLanguage.preferLatin("Apple Store", ""))
    }

    @Test
    fun `英文模型若读出大量汉字则不算英文页`() {
        // 拉丁模型对中文页面也会吐字（噪声），这种结果绝不能顶掉中文结果
        val latin = "支付成功 金额 商户 收款方 交易单号 支付时间"
        assertFalse(OcrLanguage.preferLatin("支付成功 21.60", latin))
    }

    @Test
    fun `字符统计口径`() {
        assertEquals(4, OcrLanguage.countCjk("支付成功abc"))
        assertEquals(3, OcrLanguage.countLatin("支付成功abc"))
        assertEquals(7, OcrLanguage.usefulChars("支付成功abc"))
    }

    @Test
    fun `双语合并只修正纯英文行`() {
        val zh = listOf(
            OcrLine("支付成功", 10, 10, 100, 30),
            OcrLine("Ap le S ore", 10, 40, 200, 60)
        )
        val latin = listOf(
            OcrLine("zhifuchenggong", 10, 10, 100, 30),
            OcrLine("Apple Store", 10, 40, 200, 60)
        )
        val merged = OcrLanguage.mergeLines(zh, latin)
        assertEquals(2, merged.size)
        // 中文行不被拉丁噪声顶掉
        assertEquals("支付成功", merged[0].text)
        // 纯英文行换成拉丁模型更准的文本，且保留中文模型的坐标
        assertEquals("Apple Store", merged[1].text)
        assertEquals(zh[1].left, merged[1].left)
        assertEquals(zh[1].top, merged[1].top)
    }

    @Test
    fun `中文模型漏掉的英文行被补进来`() {
        val zh = listOf(OcrLine("支付成功", 10, 10, 100, 30))
        val latin = listOf(
            OcrLine("Payment successful", 10, 10, 100, 30),
            OcrLine("Apple Store", 10, 100, 200, 120)
        )
        val merged = OcrLanguage.mergeLines(zh, latin)
        assertEquals(2, merged.size)
        assertEquals("支付成功", merged[0].text)
        assertEquals("Apple Store", merged[1].text)
    }

    @Test
    fun `中文噪声行不会被补进结果`() {
        val zh = listOf(OcrLine("支付成功", 10, 10, 100, 30))
        val latin = listOf(OcrLine("支 付 成 功", 10, 200, 100, 220))
        assertEquals(1, OcrLanguage.mergeLines(zh, latin).size)
    }

    @Test
    fun `中文页不允许补进拉丁噪声行`() {
        val zh = listOf(OcrLine("支付成功", 10, 10, 100, 30))
        val latin = listOf(OcrLine("PAY OK 12", 10, 200, 100, 220))
        assertEquals(1, OcrLanguage.mergeLines(zh, latin, allowAdditions = false).size)
        assertEquals(2, OcrLanguage.mergeLines(zh, latin, allowAdditions = true).size)
    }

    @Test
    fun `合并后的整页文本按阅读顺序重建`() {
        val lines = listOf(
            OcrLine("Apple Store", 10, 40, 200, 60),
            OcrLine("支付成功", 10, 10, 100, 30)
        )
        assertEquals("支付成功\nApple Store", OcrLanguage.composeText(lines, ""))
        assertEquals("fallback", OcrLanguage.composeText(emptyList(), "fallback"))
    }

    @Test
    fun `语言标签用于日志核对`() {
        assertEquals("zh", OcrLanguage.label("支付成功", usedLatin = false))
        assertEquals("latin", OcrLanguage.label("", usedLatin = true))
        assertEquals("zh+latin", OcrLanguage.MERGED)
        assertEquals("empty", OcrLanguage.label("", usedLatin = false))
    }
}
