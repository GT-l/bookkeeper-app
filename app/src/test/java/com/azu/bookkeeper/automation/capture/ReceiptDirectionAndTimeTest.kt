package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.core.DateTimeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * v1.7.10 真机回归：微信转账方向与「日期时刻连写」的账单时间。
 *
 * 方向：转出详情页状态行是「对方已收钱」，含收入词「已收钱」，
 * 旧词表只收「对方已收款」，于是转出被记成收入。
 * 时间：OCR 出「2026年12月23日20:07:49」时旧正则要求「日」后至少一个空格，
 * 时刻被丢掉，账单落成当天 00:00:00。
 */
class ReceiptDirectionAndTimeTest {

    @Test
    fun `转出详情页对方已收钱按金额符号记支出`() {
        val text = listOf(
            "微信转账", "-¥100.00", "转账时间", "2026年12月26日 20:00:00",
            "收款时间", "2026年12月26日 20:00:05", "对方已收钱"
        ).joinToString("\n")
        assertEquals(BillDirection.EXPENSE, WechatReceipt.direction(text))
    }

    @Test
    fun `转出页只读到对方已收钱也记支出`() {
        val text = listOf("微信转账", "¥100.00", "对方已收钱").joinToString("\n")
        assertEquals(BillDirection.EXPENSE, WechatReceipt.direction(text))
    }

    @Test
    fun `收款详情带正号仍记收入`() {
        val text = listOf(
            "微信转账", "+¥100.00", "转账时间", "2026年12月26日 20:00:00",
            "收款时间", "2026年12月26日 20:00:05", "已存入零钱"
        ).joinToString("\n")
        assertEquals(BillDirection.INCOME, WechatReceipt.direction(text))
    }

    @Test
    fun `无符号的对方已收款仍是支出`() {
        val text = listOf(
            "小明已收款", "¥100.00", "转账时间", "2026年12月26日 20:00:00",
            "收款时间", "2026年12月26日 20:00:05", "账单详情"
        ).joinToString("\n")
        assertEquals(BillDirection.EXPENSE, WechatReceipt.direction(text))
    }

    @Test
    fun `日期与时刻连写仍取到秒级交易时间`() {
        val text = listOf("微信小店", "实付 ¥7.80", "支付时间", "2026年12月23日20:07:49")
            .joinToString("\n")
        assertEquals("2026年12月23日20:07:49", ReceiptTimeResolver.transactionTimeKey(text))
        val millis = ReceiptTimeResolver.transactionTimeMillis(text)
        assertNotNull(millis)
        assertEquals("2026-12-23 20:07:49", DateTimeUtils.format(millis!!, "yyyy-MM-dd HH:mm:ss"))
    }

    @Test
    fun `日期与时刻之间有空格时结果不变`() {
        val text = "支付时间\n2026年12月23日 20:07:49"
        val millis = ReceiptTimeResolver.transactionTimeMillis(text)
        assertNotNull(millis)
        assertEquals("2026-12-23 20:07:49", DateTimeUtils.format(millis!!, "yyyy-MM-dd HH:mm:ss"))
    }

    @Test
    fun `纯日期仍然只取到日期`() {
        assertEquals("2026年12月23日", ReceiptTimeResolver.transactionTimeKey("支付时间\n2026年12月23日"))
    }
}
