package com.azu.bookkeeper.automation.dedup

/**
 * 疑似重复 → 转人工校验的判定（v1.4.8，纯函数，可 JVM 单测）。
 *
 * 修复点：旧分支是 `amountTimeRepeat || recentSame >= 2`，而
 * [AmountTimeDedup.ADJACENT_SECONDS] 在 v1.3.40 扩到 60s 后，
 * 「60 秒内同金额」会**无条件**转人工——连续买两杯同价咖啡、便利店分两次结账
 * 都会被要求排查，这是「老弹确认窗」的高频来源。
 *
 * 现在只按「库里已有几笔同账本 / 同商户 / 同金额」判断：
 * - recentSame 0 / 1：本次最多是第 1 / 2 笔，按确定重复走轻提示丢弃；
 * - recentSame >= 2：本次是第 3 笔及以上，才转人工，让用户判断是否真的连续消费。
 *
 * 时间 + 金额命中（amountTimeRepeat）仍用于决定是否进入判重分支，但不再单独触发人工校验。
 */
object SuspectedDuplicatePolicy {

    const val HIT_THRESHOLD = 2

    fun shouldRequestVerification(
        recentSame: Int,
        hitThreshold: Int = HIT_THRESHOLD
    ): Boolean = recentSame >= hitThreshold
}
