package com.azu.bookkeeper.automation.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

/** v1.3.25：一类 OCR 变体一次解决，不再逐词打补丁。 */
class OcrTextNormalizerTest {

    @Test
    fun `真机繁体错字归一化为简体`() {
        assertEquals("商户全称", OcrTextNormalizer.normalize("商戶全称"))
        assertEquals("当前状态", OcrTextNormalizer.normalize("当前狀态"))
        assertEquals("支付时间", OcrTextNormalizer.normalize("支付时闻"))
        assertEquals("中信银行储蓄卡", OcrTextNormalizer.normalize("中信銀行储蓄卡"))
    }

    @Test
    fun `归一化幂等`() {
        val once = OcrTextNormalizer.normalize("商戶全称 当前狀态 支付时闻")
        assertEquals(once, OcrTextNormalizer.normalize(once))
    }

    @Test
    fun `归一化后按行切分`() {
        val lines = OcrTextNormalizer.normalizeLines("商戶全称\n\n支付成功\n  -21.60  ")
        assertEquals(listOf("商户全称", "支付成功", "-21.60"), lines)
    }
}
