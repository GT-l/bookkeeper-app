package com.azu.bookkeeper.automation.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.4.2：页面结构指纹单测——同一页面只认结构，不认金额/单号/时间。 */
class PageFingerprintTest {

    private val pkg = "com.azu.wallet"

    @Test
    fun `同页不同金额得到相同指纹`() {
        val a = "支付成功\n实付 ¥12.34\n交易单号 4200001234567890"
        val b = "支付成功\n实付 ¥98.76\n交易单号 4200001234567890"
        assertEquals(PageFingerprint.normalize(a), PageFingerprint.normalize(b))
        assertEquals(PageFingerprint.of(pkg, a), PageFingerprint.of(pkg, b))
    }

    @Test
    fun `同页不同单号得到相同指纹`() {
        val a = "账单详情 收款方 某商户 实付¥12.34 订单号 1234567890123456"
        val b = "账单详情 收款方 某商户 实付¥12.34 订单号 6543210987654321"
        assertEquals(PageFingerprint.normalize(a), PageFingerprint.normalize(b))
        assertEquals(PageFingerprint.of(pkg, a), PageFingerprint.of(pkg, b))
    }

    @Test
    fun `同页不同时间得到相同指纹`() {
        val a = "支付成功 2026-12-02 12:34 实付 ¥12.34"
        val b = "支付成功 2027-01-03 09:05 实付 ¥12.34"
        assertEquals(PageFingerprint.normalize(a), PageFingerprint.normalize(b))
        assertEquals(PageFingerprint.of(pkg, a), PageFingerprint.of(pkg, b))
    }

    @Test
    fun `不同页面得到不同指纹`() {
        val pay = PageFingerprint.of(pkg, "支付成功 实付 ¥12.34")
        val transfer = PageFingerprint.of(pkg, "转账成功 收款方 张三 金额 ¥12.34")
        val bill = PageFingerprint.of(pkg, "账单详情 退款成功 ¥12.34")
        assertNotEquals(pay, transfer)
        assertNotEquals(pay, bill)
        assertNotEquals(transfer, bill)
    }

    @Test
    fun `空文本有确定结果且不抛异常`() {
        assertEquals("", PageFingerprint.normalize(""))
        assertEquals(PageFingerprint.of(pkg, ""), PageFingerprint.of(pkg, ""))
        assertEquals(32, PageFingerprint.of(pkg, "").length)
    }

    @Test
    fun `金额被剥离且保留占位符`() {
        val normalized = PageFingerprint.normalize("实付 ¥12.34 元，另 12.34元，合计 ￥1,234.56")
        assertFalse(normalized.contains("12.34"))
        assertFalse(normalized.contains("1,234"))
        assertTrue(normalized.contains("<AMT>"))
    }

    @Test
    fun `六位以上连续数字被剥离`() {
        val normalized = PageFingerprint.normalize("订单号 4200001234567890 时间戳 1764669240000")
        assertFalse(normalized.contains("4200001234567890"))
        assertFalse(normalized.contains("1764669240000"))
        assertTrue(normalized.contains("<NUM>"))
    }

    @Test
    fun `日期时间被剥离`() {
        val a = PageFingerprint.normalize("2026-12-02 12:34")
        val b = PageFingerprint.normalize("2027-01-03 09:05")
        assertEquals("<DT>", a)
        assertEquals(a, b)
        assertFalse(a.contains("2026"))

        val c = PageFingerprint.normalize("12月2日 支付成功")
        val d = PageFingerprint.normalize("11月30日 支付成功")
        assertEquals(c, d)
        assertTrue(c.contains("<DATE>"))
        assertTrue(c.contains("支付成功"))
    }

    @Test
    fun `中文结构词被保留`() {
        val normalized = PageFingerprint.normalize("支付成功 转账 收款 账单详情 收款方 实付 退款")
        listOf("支付成功", "转账", "收款", "账单详情", "收款方", "实付", "退款").forEach {
            assertTrue("结构词 $it 应保留", normalized.contains(it))
        }
    }

    @Test
    fun `超长文本按前二百字归一化且不超时`() {
        val longText = "支付成功 实付 ¥12.34 ".repeat(20_000)
        val started = System.nanoTime()
        val normalized = PageFingerprint.normalize(longText)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertTrue("归一化耗时 ${elapsedMs}ms 应远小于 2s", elapsedMs < 2_000L)
        assertEquals(PageFingerprint.normalize(longText.take(200)), normalized)
    }

    @Test
    fun `包名参与指纹`() {
        val text = "支付成功 实付 ¥12.34"
        assertNotEquals(PageFingerprint.of("com.a.pay", text), PageFingerprint.of("com.b.pay", text))
    }

    @Test
    fun `英文标签保留且归一化幂等`() {
        val normalized = PageFingerprint.normalize("PAY SUCCESS  ¥12.34  order 4200001234567890")
        assertTrue(normalized.contains("PAYSUCCESS"))
        assertTrue(normalized.contains("order"))
        assertEquals(normalized, PageFingerprint.normalize(normalized))
    }
}
