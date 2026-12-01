package com.azu.bookkeeper.ui.home

import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.domain.model.Bill
import java.util.Locale

/**
 * C 组：消费记录按月 / 按日折叠的纯函数层。
 *
 * 折叠只影响 UI 分组与展示，**绝不改变数据库查询结果，也不改变全局统计**：
 * 全局 incomeFen / expenseFen 仍由未折叠的 dayGroups 求和；这里只决定 LazyColumn 渲染哪些行。
 * 纯 JVM 可测。
 */
object BillCollapse {

    /** 月 key：yyyy-MM（与 UI item key month_${yyyymm} 对应）。 */
    fun monthKey(dayStartMillis: Long): String {
        val instant = java.time.Instant.ofEpochMilli(dayStartMillis)
        val date = instant.atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        return String.format(Locale.US, "%04d-%02d", date.year, date.monthValue)
    }

    /** UI item key：month_yyyymm（稳定唯一）。 */
    fun monthItemKey(month: String): String = "month_${month.replace("-", "")}"

    /** UI item key：day_<dayStart>（稳定唯一，避免与月 key 冲突）。 */
    fun dayItemKey(dayStart: Long): String = "day_$dayStart"

    /** 折叠某月后，该月所有日组都不进入渲染列表。 */
    fun visibleGroups(
        groups: List<HomeViewModel.DayGroup>,
        collapsedMonths: Set<String>,
        collapsedDays: Set<Long>
    ): List<HomeViewModel.DayGroup> = groups.filter { group ->
        val month = monthKey(group.dayStart)
        month !in collapsedMonths && group.dayStart !in collapsedDays
    }

    /** 折叠日的占位行文本：已折叠 N 笔 · 支 ¥xx（收 / 支都算笔数）。 */
    fun collapsedDayPlaceholder(group: HomeViewModel.DayGroup): String =
        "已折叠 ${group.bills.size} 笔 · 支 ${com.azu.bookkeeper.core.Money.format(group.expenseFen)}"

    /** 月小计：由该月所有日组汇总，不受折叠状态影响。 */
    fun monthTotals(groups: List<HomeViewModel.DayGroup>, month: String): Pair<Long, Long> {
        var income = 0L
        var expense = 0L
        groups.forEach { group ->
            if (monthKey(group.dayStart) == month) {
                income += group.incomeFen
                expense += group.expenseFen
            }
        }
        return income to expense
    }
}
