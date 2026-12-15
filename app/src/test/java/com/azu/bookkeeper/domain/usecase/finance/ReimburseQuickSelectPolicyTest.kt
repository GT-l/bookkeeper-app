package com.azu.bookkeeper.domain.usecase.finance

import com.azu.bookkeeper.core.DateTimeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.5.5：报销单列表按整时间段 / 整用途快速圈选单测。 */
class ReimburseQuickSelectPolicyTest {

    private val now = DateTimeUtils.parse("2026-12-15 12:00", "yyyy-MM-dd HH:mm")!!
    private val todayMorning = DateTimeUtils.parse("2026-12-15 09:00", "yyyy-MM-dd HH:mm")!!
    private val yesterday = DateTimeUtils.parse("2026-12-14 09:00", "yyyy-MM-dd HH:mm")!!
    private val earlierThisMonth = DateTimeUtils.parse("2026-12-03 09:00", "yyyy-MM-dd HH:mm")!!
    private val lastMonth = DateTimeUtils.parse("2026-11-20 09:00", "yyyy-MM-dd HH:mm")!!

    @Test
    fun `时间段判定覆盖今日本周本月与全部`() {
        assertTrue(ReimburseQuickSelectPolicy.matchesTime(todayMorning, ReimburseTimeRange.TODAY, now))
        assertFalse(ReimburseQuickSelectPolicy.matchesTime(yesterday, ReimburseTimeRange.TODAY, now))

        // 2026-12-15 是周二，本周从 12-14 周一开始
        assertTrue(ReimburseQuickSelectPolicy.matchesTime(yesterday, ReimburseTimeRange.WEEK, now))
        assertFalse(ReimburseQuickSelectPolicy.matchesTime(earlierThisMonth, ReimburseTimeRange.WEEK, now))

        assertTrue(ReimburseQuickSelectPolicy.matchesTime(earlierThisMonth, ReimburseTimeRange.MONTH, now))
        assertFalse(ReimburseQuickSelectPolicy.matchesTime(lastMonth, ReimburseTimeRange.MONTH, now))
        assertTrue(ReimburseQuickSelectPolicy.matchesTime(lastMonth, ReimburseTimeRange.ALL, now))
    }

    @Test
    fun `按时间与用途叠加当前状态筛选圈选`() {
        val candidates = listOf(
            ReimburseQuickSelectPolicy.Candidate(1L, 0, todayMorning, "餐饮"),
            ReimburseQuickSelectPolicy.Candidate(2L, 0, earlierThisMonth, "餐饮"),
            ReimburseQuickSelectPolicy.Candidate(3L, 0, earlierThisMonth, "交通"),
            ReimburseQuickSelectPolicy.Candidate(4L, 2, earlierThisMonth, "餐饮"),
            ReimburseQuickSelectPolicy.Candidate(5L, 0, lastMonth, "餐饮")
        )

        val monthFoodPending = ReimburseQuickSelectPolicy.select(
            candidates, statusFilter = 0, timeRange = ReimburseTimeRange.MONTH, purpose = "餐饮", nowMillis = now
        )
        assertEquals(setOf(1L, 2L), monthFoodPending)

        val pendingAllTime = ReimburseQuickSelectPolicy.select(
            candidates, statusFilter = 0, timeRange = ReimburseTimeRange.ALL, purpose = null, nowMillis = now
        )
        assertEquals(setOf(1L, 2L, 3L, 5L), pendingAllTime)

        val allStatusThisMonthTraffic = ReimburseQuickSelectPolicy.select(
            candidates, statusFilter = -1, timeRange = ReimburseTimeRange.MONTH, purpose = "交通", nowMillis = now
        )
        assertEquals(setOf(3L), allStatusThisMonthTraffic)
    }
}
