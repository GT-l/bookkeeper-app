package com.azu.bookkeeper.domain.usecase.stats

import com.azu.bookkeeper.domain.model.ReportEntry
import com.azu.bookkeeper.domain.model.BillType
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import javax.inject.Inject

/** 某一天的收支汇总（日历视图 / 热力图的最小单元）。 */
data class DaySummary(
    val date: LocalDate,
    val expenseFen: Long = 0L,
    val incomeFen: Long = 0L,
    val count: Int = 0
) {
    val hasData: Boolean get() = count > 0
}

/** 环比 / 同比对比结果；基期为 0 时 ratio 记为 null（避免除零）。 */
data class CompareResult(
    val currentFen: Long,
    val baseFen: Long,
    val ratio: Float?,
    val deltaFen: Long
) {
    val hasBase: Boolean get() = baseFen > 0L
    /** 是否为增长（支出增长通常是坏事，UI 用不同颜色）。 */
    val increased: Boolean get() = deltaFen > 0L
}

/**
 * 统计增强的纯计算：日历聚合 / 月度热力 / 同比环比。
 *
 * 全部是纯函数（只吃 List<ReportEntry>，不查库），便于 JVM 单测；
 * 调用方负责把账本与时间范围里的账单查出来传进来。
 */
class StatsEnhanceCalculator @Inject constructor() {

    /** 按自然日聚合；余额校准流水与转账不算进收支。 */
    fun aggregateByDay(bills: List<ReportEntry>): Map<LocalDate, DaySummary> {
        val zone = ZoneId.systemDefault()
        val mutable = mutableMapOf<LocalDate, DaySummary>()
        bills.forEach { bill ->
            if (bill.amountFen <= 0L || bill.isAdjustment || bill.billType == BillType.TRANSFER) return@forEach
            val date = Instant.ofEpochMilli(bill.billTime).atZone(zone).toLocalDate()
            val prev = mutable[date] ?: DaySummary(date)
            mutable[date] = when (bill.billType) {
                BillType.EXPENSE -> prev.copy(
                    expenseFen = prev.expenseFen + bill.amountFen,
                    count = prev.count + 1
                )
                BillType.INCOME -> prev.copy(
                    incomeFen = prev.incomeFen + bill.amountFen,
                    count = prev.count + 1
                )
                else -> prev
            }
        }
        return mutable
    }

    /** 生成日历网格数据：当月 1 号到月末，缺失日期补 0。 */
    fun monthCalendar(bills: List<ReportEntry>, yearMonth: YearMonth): List<DaySummary> {
        return calendar(aggregateByDay(bills), yearMonth)
    }

    private fun calendar(byDay: Map<LocalDate, DaySummary>, yearMonth: YearMonth): List<DaySummary> {
        return (1..yearMonth.lengthOfMonth()).map { day ->
            val date = yearMonth.atDay(day)
            byDay[date] ?: DaySummary(date)
        }
    }

    data class CalendarSummary(
        val days: List<DaySummary>,
        val heatmap: List<Pair<YearMonth, Long>>,
        val mom: CompareResult,
        val yoy: CompareResult
    )

    /** 只遍历账单一次。同比基期是第 13 个月，不在 12 格热力图中显示。 */
    fun summarize(bills: List<ReportEntry>, month: YearMonth): CalendarSummary {
        val days = aggregateByDay(bills)
        val sums = monthlyExpenses(days)
        val current = sums[month] ?: 0L
        return CalendarSummary(
            calendar(days, month),
            heatmap(sums, month, 12),
            compare(current, sums[month.minusMonths(1)] ?: 0L),
            compare(current, sums[month.minusYears(1)] ?: 0L)
        )
    }

    private fun heatmap(sums: Map<YearMonth, Long>, endMonth: YearMonth, months: Int) =
        (months - 1 downTo 0).map { offset ->
            val ym = endMonth.minusMonths(offset.toLong())
            ym to (sums[ym] ?: 0L)
        }

    fun monthlyHeatmap(bills: List<ReportEntry>, endMonth: YearMonth, months: Int = 12): List<Pair<YearMonth, Long>> {
        return heatmap(monthlyExpenses(aggregateByDay(bills)), endMonth, months)
    }

    private fun monthlyExpenses(days: Map<LocalDate, DaySummary>): Map<YearMonth, Long> {
        val sums = mutableMapOf<YearMonth, Long>()
        for ((date, day) in days) {
            val key = YearMonth.from(date)
            sums[key] = (sums[key] ?: 0L) + day.expenseFen
        }
        return sums
    }

    private fun monthOf(time: Long) = YearMonth.from(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    fun monthOverMonth(bills: List<ReportEntry>, nowMillis: Long) = summarize(bills, monthOf(nowMillis)).mom

    fun yearOverYear(bills: List<ReportEntry>, nowMillis: Long) = summarize(bills, monthOf(nowMillis)).yoy

    private fun compare(current: Long, base: Long): CompareResult = CompareResult(
        currentFen = current,
        baseFen = base,
        ratio = if (base > 0L) current.toFloat() / base.toFloat() else null,
        deltaFen = current - base
    )

    /** 年度累计支出（用于年度预算进度）。 */
    fun yearExpense(bills: List<ReportEntry>, year: Int): Long {
        val zone = ZoneId.systemDefault()
        val start = LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        return bills.asSequence().filter {
            it.amountFen > 0L && !it.isAdjustment && it.billType == BillType.EXPENSE && it.billTime in start until end
        }.sumOf { it.amountFen }
    }
}
