package com.azu.bookkeeper.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** R04：周期日期按本地日历从原始锚点推算，避免固定 24 小时 / 31 日逐月漂移。 */
class RecurringScheduleTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun millis(date: String, time: String = "09:30:15"): Long =
        LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()

    private fun dates(
        cycle: CycleType,
        anchor: String,
        through: String,
        end: String? = null
    ): List<String> = RecurringSchedule.occurrenceDates(
        cycleType = cycle,
        anchorTime = millis(anchor),
        endTime = end?.let { millis(it, "23:59:59") } ?: 0L,
        throughDate = LocalDate.parse(through),
        zone = zone
    ).map { it.toString() }

    @Test fun noneCycleProducesNothing() {
        assertTrue(dates(CycleType.NONE, "2026-01-01", "2026-12-31").isEmpty())
    }

    @Test fun dailyIncludesAnchorAndBackfillAfterMissedDays() {
        // Worker 漏跑两天：一次补跑从锚点到今天全部缺失日期，区间含两端。
        assertEquals(
            listOf("2026-03-01", "2026-03-02", "2026-03-03"),
            dates(CycleType.DAILY, "2026-03-01", "2026-03-03")
        )
    }

    @Test fun weeklyKeepsAnchorWeekday() {
        assertEquals(
            listOf("2026-03-02", "2026-03-09", "2026-03-16"),
            dates(CycleType.WEEKLY, "2026-03-02", "2026-03-18")
        )
    }

    @Test fun monthlyOn31stAnchorsFromOriginalDayNotDrift() {
        // 1/31 → 2/28 → 3/31（从原始锚点 +2 月回到 31 日，不漂移到 28 日）
        assertEquals(
            listOf("2026-01-31", "2026-02-28", "2026-03-31", "2026-04-30"),
            dates(CycleType.MONTHLY, "2026-01-31", "2026-04-30")
        )
    }

    @Test fun monthlyCrossesLeapFebruary() {
        assertEquals(
            listOf("2028-01-31", "2028-02-29", "2028-03-31"),
            dates(CycleType.MONTHLY, "2028-01-31", "2028-03-31")
        )
    }

    @Test fun yearlyFromLeapDayFallsOnFeb28ThenBackTo29() {
        // 闰日锚点：2024-02-29 → 2025-02-28（平年）→ 2026-02-28 → 2027-02-28 → 2028-02-29（闰年）
        assertEquals(
            listOf("2024-02-29", "2025-02-28", "2026-02-28", "2027-02-28", "2028-02-29"),
            dates(CycleType.YEARLY, "2024-02-29", "2028-02-29")
        )
    }

    @Test fun endDateIsInclusiveAndStopsAfterwards() {
        assertEquals(
            listOf("2026-03-01", "2026-03-02", "2026-03-03"),
            dates(CycleType.DAILY, "2026-03-01", "2026-03-10", end = "2026-03-03")
        )
    }

    @Test fun throughDateBeforeAnchorProducesNothing() {
        assertTrue(dates(CycleType.DAILY, "2026-03-05", "2026-03-04").isEmpty())
    }

    @Test fun occurrenceKeepsAnchorLocalTime() {
        val anchor = millis("2026-01-31", "08:05:07")
        val occurrence = RecurringSchedule.occurrenceTimeMillis(
            anchorTime = anchor,
            date = LocalDate.parse("2026-02-28"),
            zone = zone
        )
        val local = java.time.Instant.ofEpochMilli(occurrence).atZone(zone).toLocalTime()
        assertEquals(LocalTime.parse("08:05:07"), local)
        assertEquals(LocalDate.parse("2026-02-28"), RecurringSchedule.localDate(occurrence, zone))
    }

    @Test fun sameDayRerunYieldsSameDateKeys() {
        val first = dates(CycleType.DAILY, "2026-03-01", "2026-03-03")
        val second = dates(CycleType.DAILY, "2026-03-01", "2026-03-03")
        assertEquals(first, second)
        assertEquals(first.size, first.toSet().size)
    }
}
