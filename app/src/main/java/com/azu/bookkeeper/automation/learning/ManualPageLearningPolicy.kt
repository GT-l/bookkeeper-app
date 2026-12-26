package com.azu.bookkeeper.automation.learning

/**
 * v1.5.0：手动识屏页面学习策略（纯函数，可 JVM 单测）。
 *
 * 设计取舍：
 * - **同一页面**用 PageFingerprint 精确匹配，不做模糊匹配，避免把「同 App 的其它页面」误学进来；
 * - 门槛 3 次，且要求三次发生在 7 天活跃窗口内。隔太久才想起来手动识屏一次不算「频繁」，
 *   此时计数清零重新累积，避免几个月后被一次偶然操作激活；
 * - 学习只会「开启」不会自动「关闭」：关闭由用户的误报反馈（FeedbackAdaptionPolicy）负责，
 *   这样用户手动纠错后自动触发会立即停掉，不会被学习策略重新放开。
 */
object ManualPageLearningPolicy {

    /** 同一页面累计 3 次手动识屏成功后才开始自动触发。 */
    const val MIN_SAMPLES = 3

    /** 两次手动识屏间隔超过 7 天则重新累积。 */
    const val RESET_AFTER_MS = 7L * 24L * 60L * 60L * 1000L

    data class Snapshot(
        val sampleCount: Int = 0,
        val firstSeenAt: Long = 0L,
        val lastSeenAt: Long = 0L,
        val learned: Boolean = false
    )

    /**
     * 记录一次「手动识屏且成功抽到金额」。
     *
     * @param previous 该页面指纹的既有统计，首次出现传 null
     * @param nowMs 本次发生时间
     */
    fun onManualCapture(previous: Snapshot?, nowMs: Long): Snapshot {
        if (previous == null || previous.sampleCount <= 0) {
            return Snapshot(sampleCount = 1, firstSeenAt = nowMs, lastSeenAt = nowMs, learned = false)
        }
        // 时钟回拨按「刚刚发生过」处理，不清零也不异常累积
        val gap = if (nowMs < previous.lastSeenAt) 0L else nowMs - previous.lastSeenAt
        if (gap >= RESET_AFTER_MS || (!previous.learned && nowMs - previous.firstSeenAt >= RESET_AFTER_MS)) {
            // 只重置「频繁度」的累积，不撤销已经学到的结果。
            // 已经学过的页面即使隔了一个月再来，也应该继续自动识别；
            // 是否该停用由用户在成功卡上点「记错了」的反馈决定。
            return Snapshot(
                sampleCount = 1,
                firstSeenAt = nowMs,
                lastSeenAt = nowMs,
                learned = previous.learned
            )
        }
        val count = previous.sampleCount + 1
        return Snapshot(
            sampleCount = count,
            firstSeenAt = if (previous.firstSeenAt > 0L) {
                minOf(previous.firstSeenAt, nowMs)
            } else {
                nowMs
            },
            lastSeenAt = nowMs,
            learned = previous.learned || count >= MIN_SAMPLES
        )
    }
}
