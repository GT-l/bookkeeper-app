package com.azu.bookkeeper.domain.usecase.finance

import com.azu.bookkeeper.core.DateTimeUtils

/** 报销单列表快速选择的时间段。 */
enum class ReimburseTimeRange(val label: String) {
    ALL("全部"),
    TODAY("今日"),
    WEEK("本周"),
    MONTH("本月")
}

/**
 * v1.5.5：报销单列表的批量快速选择纯函数（无 Android 依赖，可 JVM 单测）。
 *
 * 支持「整个时间段」和「整个用途」两种维度，同时叠加当前状态筛选：
 * 选「本月」只会选中本月内的待提交/待到账等当前筛选状态下的报销单，不会把其它状态的也带上。
 */
object ReimburseQuickSelectPolicy {

    data class Candidate(
        val id: Long,
        val statusCode: Int,
        val timeMillis: Long,
        val purpose: String
    )

    fun matchesTime(
        timeMillis: Long,
        range: ReimburseTimeRange,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        if (range == ReimburseTimeRange.ALL) return true
        if (timeMillis <= 0L) return false
        val (start, end) = when (range) {
            ReimburseTimeRange.TODAY ->
                DateTimeUtils.startOfDay(nowMillis) to DateTimeUtils.endOfDay(nowMillis)
            ReimburseTimeRange.WEEK ->
                DateTimeUtils.startOfWeek(nowMillis) to DateTimeUtils.endOfDay(nowMillis)
            ReimburseTimeRange.MONTH ->
                DateTimeUtils.startOfMonth(nowMillis) to DateTimeUtils.endOfMonth(nowMillis)
            ReimburseTimeRange.ALL -> 0L to Long.MAX_VALUE
        }
        return timeMillis in start..end
    }

    fun matchesPurpose(candidatePurpose: String, selectedPurpose: String?): Boolean {
        if (selectedPurpose.isNullOrBlank()) return true
        return candidatePurpose == selectedPurpose
    }

    fun select(
        candidates: List<Candidate>,
        statusFilter: Int,
        timeRange: ReimburseTimeRange,
        purpose: String?,
        nowMillis: Long = System.currentTimeMillis()
    ): Set<Long> = candidates
        .filter { candidate ->
            (statusFilter < 0 || candidate.statusCode == statusFilter) &&
                matchesTime(candidate.timeMillis, timeRange, nowMillis) &&
                matchesPurpose(candidate.purpose, purpose)
        }
        .map { it.id }
        .toSet()
}
