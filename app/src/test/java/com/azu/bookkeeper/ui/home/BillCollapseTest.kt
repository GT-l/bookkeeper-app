package com.azu.bookkeeper.ui.home

import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** C5：消费记录按月 / 按日折叠的回归单测。 */
class BillCollapseTest {

    private val day1 = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli()
    private val day2 = Instant.parse("2026-12-02T00:00:00Z").toEpochMilli()
    private val janDay = Instant.parse("2026-01-05T00:00:00Z").toEpochMilli()

    private fun group(dayStart: Long, expense: Long = 100L, count: Int = 2) =
        HomeViewModel.DayGroup(
            dayStart = dayStart,
            incomeFen = 0L,
            expenseFen = expense,
            bills = (1..count).map { id ->
                Bill(
                    billId = id.toLong(),
                    bookId = 1L,
                    amountFen = expense / count,
                    billType = BillType.EXPENSE,
                    billTime = dayStart + id * 1_000L
                )
            }
        )

    @Test
    fun `折叠某月后groups不包含该月任何日组`() {
        val groups = listOf(group(day1), group(day2), group(janDay))
        val month = BillCollapse.monthKey(day1)
        val visible = BillCollapse.visibleGroups(groups, setOf(month), emptySet())
        assertTrue(visible.none { BillCollapse.monthKey(it.dayStart) == month })
        assertEquals(1, visible.size)
        assertEquals(janDay, visible.first().dayStart)
    }

    @Test
    fun `折叠某日后该组bills不渲染`() {
        val groups = listOf(group(day1))
        val visible = BillCollapse.visibleGroups(groups, emptySet(), setOf(day1))
        // 折叠日组不进入可见列表，由占位行替代
        assertTrue(visible.isEmpty())
    }

    @Test
    fun `折叠占位行计数与金额正确`() {
        val placeholder = BillCollapse.collapsedDayPlaceholder(group(day1, expense = 250L, count = 3))
        assertTrue(placeholder.contains("3 笔"))
        assertTrue(placeholder.contains("¥2.50"))
    }

    @Test
    fun `月折叠不改变全局统计`() {
        val groups = listOf(group(day1, 100L), group(day2, 200L))
        val month = BillCollapse.monthKey(day1)
        val (income, expense) = BillCollapse.monthTotals(groups, month)
        // 月小计始终由全量 groups 汇总，与折叠集合无关
        assertEquals(0L, income)
        assertEquals(300L, expense)
        val visible = BillCollapse.visibleGroups(groups, setOf(month), emptySet())
        assertTrue(visible.isEmpty())
    }

    @Test
    fun `展开后恢复原始数据`() {
        // 用跨月的两个日组：折叠 12 月只隐藏该月，1 月仍可见
        val groups = listOf(group(day1), group(janDay))
        val collapsed = BillCollapse.visibleGroups(groups, setOf(BillCollapse.monthKey(day1)), emptySet())
        assertEquals(1, collapsed.size)
        assertEquals(janDay, collapsed.first().dayStart)
        val expanded = BillCollapse.visibleGroups(groups, emptySet(), emptySet())
        assertEquals(groups, expanded)
    }

    @Test
    fun `月key与item key稳定唯一`() {
        val month = BillCollapse.monthKey(day1)
        assertEquals(7, month.length)
        assertEquals('-', month[4])
        assertTrue(BillCollapse.monthItemKey(month).startsWith("month_"))
        assertFalse(BillCollapse.monthItemKey(month).contains("-"))
        assertTrue(BillCollapse.dayItemKey(day1).startsWith("day_"))
        assertEquals("day_$day2", BillCollapse.dayItemKey(day2))
    }
}
