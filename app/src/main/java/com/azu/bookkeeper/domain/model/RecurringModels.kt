package com.azu.bookkeeper.domain.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 周期账单模板领域模型（R04）。endTime = 0 明确表示无截止日期。 */
data class RecurringTemplate(
    val templateId: Long = 0L,
    val bookId: Long,
    val billType: BillType = BillType.EXPENSE,
    val amountFen: Long,
    val categoryId: Long = 0L,
    val accountFrom: Long = 0L,
    val accountTo: Long = 0L,
    val remark: String = "",
    val cycleType: CycleType,
    val anchorTime: Long,
    /** 0 = 无截止日期；非 0 时截止当天仍生成。 */
    val endTime: Long = 0L,
    val anchorBillId: Long = 0L,
    val enabled: Boolean = true,
    val source: BillSource = BillSource.MANUAL,
    val lastError: String = "",
    val createAt: Long = 0L,
    val updateAt: Long = 0L
)

/**
 * 周期日期推算（纯函数，JVM 可测）。
 *
 * 所有日期都从原始锚点按本地日历直接加 N 个周期（LocalDate.plusDays/plusWeeks/plusMonths/plusYears），
 * 不用固定 24 小时 / 30 天换算：
 * - 1 月 31 日按月：2 月 28/29 日，3 月 31 日（从原始锚点加 2 个月会回到 31 日，不漂移到 28 日）；
 * - 2 月 29 日按年：平年 2 月 28 日，闰年回到 2 月 29 日；
 * - 截止时间按「截止当天结束」处理，endTime = 0 表示无截止日期。
 */
object RecurringSchedule {

    private const val MAX_ITERATIONS = 20_000

    fun localDate(timeMillis: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        Instant.ofEpochMilli(timeMillis).atZone(zone).toLocalDate()

    fun dateKey(date: LocalDate): String = date.toString()

    /** 从原始锚点推算 [anchor, throughDate] 之间（含两端）、且不晚于截止日期的全部发生日期。 */
    fun occurrenceDates(
        cycleType: CycleType,
        anchorTime: Long,
        endTime: Long,
        throughDate: LocalDate,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<LocalDate> {
        if (cycleType == CycleType.NONE) return emptyList()
        val anchorDate = localDate(anchorTime, zone)
        val endDate = if (endTime > 0L) localDate(endTime, zone) else null
        if (throughDate < anchorDate) return emptyList()
        val result = ArrayList<LocalDate>()
        var n = 0L
        while (n < MAX_ITERATIONS) {
            val date = when (cycleType) {
                CycleType.DAILY -> anchorDate.plusDays(n)
                CycleType.WEEKLY -> anchorDate.plusWeeks(n)
                CycleType.MONTHLY -> anchorDate.plusMonths(n)
                CycleType.YEARLY -> anchorDate.plusYears(n)
                CycleType.NONE -> break
            }
            if (date > throughDate) break
            if (endDate != null && date > endDate) break
            result += date
            n++
        }
        return result
    }

    /** 某次发生日期对应的本地时刻：保持锚点的时分秒，按本地时区落成毫秒。 */
    fun occurrenceTimeMillis(
        anchorTime: Long,
        date: LocalDate,
        zone: ZoneId = ZoneId.systemDefault()
    ): Long = date.atTime(Instant.ofEpochMilli(anchorTime).atZone(zone).toLocalTime())
        .atZone(zone)
        .toInstant()
        .toEpochMilli()
}
