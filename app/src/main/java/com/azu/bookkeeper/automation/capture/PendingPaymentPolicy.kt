package com.azu.bookkeeper.automation.capture

/**
 * v1.3.31：收银台缓存的防污染策略（P0-4，纯函数可单测）。
 *
 * 缓存只解决「成功页读不到金额」这一种情况。真机日志里它会被两类脏数据污染：
 * 1. 上一笔的商户/金额残留到下一笔（包名虽隔离，但同包名连续付款时会串）；
 * 2. 促销价（秒杀 / 限时省）被当成等待支付的金额。
 *
 * 策略：
 * - 包名必须一致；
 * - 超过 [TTL_MS] 一律丢弃，超过 [SHORT_WINDOW_MS] 不再用来补字段；
 * - 若成功页自己读到了金额，与缓存金额不一致时**整条缓存都不用**（宁可漏补，不可错补）；
 * - 金额/商户都为空的条目不产生价值，直接丢弃。
 */
object PendingPaymentPolicy {

    const val TTL_MS = 5L * 60L * 1000L

    /** 跨「收银台 → 成功页」的合理时间：超过它就可能是上一笔残留。 */
    const val SHORT_WINDOW_MS = 60L * 1000L

    fun isExpired(item: PendingPayment, nowMillis: Long, ttlMs: Long = TTL_MS): Boolean {
        val age = nowMillis - item.at
        // 时钟回拨按「刚见过」处理，不因为系统时间跳变而丢掉可用缓存
        return age > ttlMs
    }

    fun shouldUse(
        item: PendingPayment,
        packageName: String,
        observedAmountFen: Long?,
        nowMillis: Long,
        ttlMs: Long = TTL_MS,
        shortWindowMs: Long = SHORT_WINDOW_MS
    ): Boolean {
        if (item.packageName != packageName) return false
        if (isExpired(item, nowMillis, ttlMs)) return false
        val age = nowMillis - item.at
        if (age > shortWindowMs) return false
        if (item.amountFen <= 0L && item.merchant.isBlank()) return false
        // 成功页自己读到金额且明确不同 → 缓存来自上一笔或促销位，整条不用
        if (observedAmountFen != null && observedAmountFen > 0L &&
            item.amountFen > 0L && item.amountFen != observedAmountFen
        ) return false
        return true
    }
}
