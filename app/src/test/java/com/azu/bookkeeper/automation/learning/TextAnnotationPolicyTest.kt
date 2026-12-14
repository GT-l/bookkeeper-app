package com.azu.bookkeeper.automation.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextAnnotationPolicyTest {

    private val sampleText = "支付成功\n¥21.60\n商户：某某便利店\n备注：咖啡\n交易时间 2026-12-07 10:00"

    @Test
    fun `splitLines 保留顺序并去掉空行`() {
        val lines = TextAnnotationPolicy.splitLines("  A  \n\n  B  \n")
        assertEquals(listOf("A", "B"), lines)
    }

    @Test
    fun `normalizeLine 接受原文里真实存在的行`() {
        assertEquals("¥21.60", TextAnnotationPolicy.normalizeLine(sampleText, "  ¥21.60  "))
    }

    @Test
    fun `normalizeLine 拒绝原文里不存在的行`() {
        assertEquals("", TextAnnotationPolicy.normalizeLine(sampleText, "¥999.00"))
    }

    @Test
    fun `normalizeLine 空输入返回空`() {
        assertEquals("", TextAnnotationPolicy.normalizeLine(sampleText, "  "))
    }

    @Test
    fun `方向归一化只接受支付收款`() {
        assertEquals(TextAnnotationPolicy.DIRECTION_EXPENSE, TextAnnotationPolicy.normalizeDirection(" expense "))
        assertEquals(TextAnnotationPolicy.DIRECTION_INCOME, TextAnnotationPolicy.normalizeDirection(" INCOME "))
        assertEquals("", TextAnnotationPolicy.normalizeDirection("转账"))
    }

    @Test
    fun `方向归一化大小写不敏感但拒绝中文别名`() {
        // UI 写入的是 DIRECTION_EXPENSE/DIRECTION_INCOME 常量（英文），中文别名不猜
        assertEquals("", TextAnnotationPolicy.normalizeDirection("收入"))
        assertEquals("", TextAnnotationPolicy.normalizeDirection("付款"))
    }

    @Test
    fun `amountDigits 负数去符号只留数字`() {
        assertEquals("5.95", TextAnnotationPolicy.amountDigits("-5.95"))
        assertEquals("5.95", TextAnnotationPolicy.amountDigits("−¥5.95元"))
        assertEquals("21.60", TextAnnotationPolicy.amountDigits("¥21.60"))
        assertEquals("1234.50", TextAnnotationPolicy.amountDigits("-1,234.50"))
    }

    @Test
    fun `amountDigits 拒绝日期单号与非正金额`() {
        assertEquals(null, TextAnnotationPolicy.amountDigits("交易时间 2026-12-07 10:00"))
        assertEquals(null, TextAnnotationPolicy.amountDigits("订单号 6931881234567890123"))
        assertEquals(null, TextAnnotationPolicy.amountDigits("-0.00"))
        assertEquals(null, TextAnnotationPolicy.amountDigits("支付成功"))
    }

    @Test
    fun `isUsable 任一项非空即可用`() {
        assertTrue(TextAnnotationPolicy.isUsable("¥21.60", "", "", ""))
        assertTrue(TextAnnotationPolicy.isUsable("", "", "", TextAnnotationPolicy.DIRECTION_INCOME))
        assertFalse(TextAnnotationPolicy.isUsable("", "", "", ""))
    }
}
