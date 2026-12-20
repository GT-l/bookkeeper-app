package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.6.0：支付中间页（收银台 / 确认付款）不记账的兜底门禁。 */
class PaymentEntryGuardTest {

    @Test
    fun `收银台确认付款页判为中间页`() {
        val text = listOf("确认付款", "¥25.00", "付款方式 余额", "立即支付").joinToString("\n")
        assertTrue(PaymentEntryGuard.isEntryLike(text))
    }

    @Test
    fun `支付成功页带付款方式字段不算中间页`() {
        val text = listOf("支付成功", "¥25.00", "付款方式 余额", "完成").joinToString("\n")
        assertFalse(PaymentEntryGuard.isEntryLike(text))
    }

    @Test
    fun `账单详情页带支付时间字段不算中间页`() {
        val text = listOf("账单详情", "¥25.00", "付款方式 余额", "支付时间 2026-12-20 18:20:01").joinToString("\n")
        assertFalse(PaymentEntryGuard.isEntryLike(text))
    }

    @Test
    fun `付款通知没有收银台字段不拦`() {
        val text = "支付宝：你已成功付款 ¥25.00，付款方式：余额"
        assertFalse(PaymentEntryGuard.isEntryLike(text))
    }

    @Test
    fun `空文本与普通文本不拦`() {
        assertFalse(PaymentEntryGuard.isEntryLike(""))
        assertFalse(PaymentEntryGuard.isEntryLike("今天天气不错"))
    }
}
