package com.azu.bookkeeper.domain.usecase.finance

import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.ReimburseStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.4.1：最近订单 → 资金往来的纯构造逻辑回归单测。 */
class FinanceEntryFactoryTest {

    private fun bill(
        id: Long = 42L,
        remark: String = "喜茶",
        amountFen: Long = 2300L,
        bookId: Long = 7L,
        accountId: Long = 9L
    ) = Bill(
        billId = id,
        bookId = bookId,
        amountFen = amountFen,
        billTime = 1_700_000_000_000L,
        remark = remark,
        accountFrom = accountId
    )

    @Test
    fun `退款必须关联原订单且金额原样继承`() {
        val source = bill()
        val refund = FinanceEntryFactory.refund(source, nowMs = 1_800_000_000_000L)
        assertEquals(42L, refund.sourceBillId)
        assertEquals(7L, refund.bookId)
        assertEquals(2300L, refund.amountFen)
        assertEquals(1_800_000_000_000L, refund.refundTime)
    }

    @Test
    fun `报销单保留来源订单与垫付账户且状态为待提交`() {
        val source = bill()
        val item = FinanceEntryFactory.reimbursement(source)
        assertEquals(42L, item.sourceBillId)
        assertEquals(9L, item.accountId)
        assertEquals(2300L, item.amountFen)
        assertEquals(ReimburseStatus.PENDING, item.status)
        assertTrue(item.title.startsWith("报销 · 喜茶"))
    }

    @Test
    fun `空备注用原订单兜底绝不臆造商户名`() {
        assertEquals("原订单", FinanceEntryFactory.subject(bill(remark = "   ")))
        assertEquals("原订单", FinanceEntryFactory.subject(bill(remark = "")))
    }

    @Test
    fun `超长备注截断到八十字符沿用项目约定`() {
        val longName = "商户".repeat(100)
        val subject = FinanceEntryFactory.subject(bill(remark = longName))
        assertEquals(80, subject.length)
        // 标题整体也截断到 80（前缀会挤掉尾部超长商户名），不会拼出 86 字
        val title = FinanceEntryFactory.reimbursement(bill(remark = longName)).title
        assertEquals(80, title.length)
        assertTrue(title.startsWith("报销 · 商户"))
    }

    @Test
    fun `登记类型文案与页面一致`() {
        assertEquals("退款", FinanceRegisterType.REFUND.label)
        assertEquals("报销", FinanceRegisterType.REIMBURSE.label)
    }
}
