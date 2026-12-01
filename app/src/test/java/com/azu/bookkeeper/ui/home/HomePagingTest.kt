package com.azu.bookkeeper.ui.home

import com.azu.bookkeeper.domain.model.Bill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页分页窗口（v1.3.39）。
 *
 * DAO 按 `LIMIT limit + 1` 多取一条，`pageWindow` 负责判断「还有更多」并把多余的一条丢掉。
 * 这里覆盖四个边界：超过一页 / 刚好等于 limit / 不足一页 / 非法 limit。
 */
class HomePagingTest {

    private fun bills(count: Int): List<Bill> = (1..count).map { index ->
        Bill(
            billId = index.toLong(),
            bookId = 1L,
            amountFen = 100L * index,
            billTime = 1_700_000_000_000L - index
        )
    }

    @Test
    fun `多取的一条说明还有更多`() {
        val window = pageWindow(bills(31), 30)
        assertEquals(30, window.bills.size)
        assertTrue(window.hasMore)
        // 保留的是最新的 30 条，多取的第 31 条不进入 UI
        assertEquals(1L, window.bills.first().billId)
        assertEquals(30L, window.bills.last().billId)
    }

    @Test
    fun `条数刚好等于 limit 时没有更多`() {
        val window = pageWindow(bills(30), 30)
        assertEquals(30, window.bills.size)
        assertFalse(window.hasMore)
    }

    @Test
    fun `不足一页时全部展示`() {
        val window = pageWindow(bills(7), 30)
        assertEquals(7, window.bills.size)
        assertFalse(window.hasMore)
    }

    @Test
    fun `非法 limit 返回空窗口`() {
        val window = pageWindow(bills(10), 0)
        assertTrue(window.bills.isEmpty())
        assertFalse(window.hasMore)
    }

    @Test
    fun `空结果不算还有更多`() {
        val window = pageWindow(emptyList(), 30)
        assertTrue(window.bills.isEmpty())
        assertFalse(window.hasMore)
    }
}
