package com.azu.bookkeeper.automation.capture

/**
 * v1.3.31：主动轮询自适应降频（P1-4 / 真机问题 A，纯函数可单测）。
 *
 * 旧实现永远 2.5s 一次，且整轮读屏都在主线程：不在支付应用时也照样
 * `rootInActiveWindow + getWindows() + collectText`，与列表滑动的 UI 争抢主线程，
 * 这就是真机「上下滑动卡顿」的主因。
 *
 * 策略：
 * - 在支付包内、且刚进入的前几次仍用 2.5s，保证结果页响应；
 * - 连续无命中逐步降到 4s / 6s；
 * - 不在支付包内则降到 5s / 10s，长时间空转不再满载。
 *
 * 命中一次就把计数清零（由调用方执行），恢复最快频率。
 */
object PollIntervalPolicy {

    const val FAST_MS = 2_500L
    const val IN_PAY_MID_MS = 4_000L
    const val IN_PAY_SLOW_MS = 6_000L
    const val IDLE_MID_MS = 5_000L
    const val IDLE_SLOW_MS = 10_000L

    fun nextInterval(consecutiveMisses: Int, inPaymentPackage: Boolean): Long {
        val misses = consecutiveMisses.coerceAtLeast(0)
        return if (inPaymentPackage) when {
            misses < 3 -> FAST_MS
            misses < 10 -> IN_PAY_MID_MS
            else -> IN_PAY_SLOW_MS
        } else when {
            misses < 2 -> FAST_MS
            misses < 6 -> IDLE_MID_MS
            else -> IDLE_SLOW_MS
        }
    }

    /** 本轮有没有拿到可用文本：有则清零，没有则 +1（封顶避免溢出）。 */
    fun nextMisses(consecutiveMisses: Int, gotText: Boolean): Int =
        if (gotText) 0 else minOf(consecutiveMisses.coerceAtLeast(0) + 1, Int.MAX_VALUE / 2)
}
