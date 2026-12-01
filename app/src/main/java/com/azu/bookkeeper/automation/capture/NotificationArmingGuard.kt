package com.azu.bookkeeper.automation.capture

/**
 * D8：通知武装闸门（独立 object，纯函数状态，无 Android 依赖）。
 *
 * 背景：通知先到、页面后到。通知本身**不构成支付成功证据**，它只把系统「武装」90 秒；
 * 真正记账还必须结合页面证据与 D3 的双证据裁决。
 * 本对象只回答「当前是否具备由通知触发的资格」，**不代表已支付、不自动记账**。
 *
 * 状态是不可变值：[arm] / [expire] 都返回新 [ArmState]，绝不修改入参。
 * [consumedIds] 与 [armedAtMs] 共用同一个 90s 生命周期并同步清理，防止无限增长。
 *
 * 冻结对象只读引用：白名单判断使用 [PaymentScreenRecognizer.isPaymentPackage]（public），
 * 不改动任何冻结对象或其词表；不使用 Regex()，无需正则。
 */
object NotificationArmingGuard {

    /** 通知武装有效期：90 秒。 */
    const val ARM_WINDOW_MS = 90_000L

    /**
     * @param consumedIds 已消费的通知 id（用于幂等；同一通知重复 arm 一律忽略）
     * @param armedAtMs 通知 id → 武装时刻（毫秒），只增不刷新
     */
    data class ArmState(
        val consumedIds: Set<String>,
        val armedAtMs: Map<String, Long>
    )

    /**
     * 标记该通知已消费并记录武装时间。
     * 已消费的通知直接忽略——**绝不刷新有效期**，避免反复投递同一通知把窗口无限延长。
     */
    fun arm(state: ArmState, notificationId: String, nowMs: Long): ArmState {
        if (state.consumedIds.contains(notificationId)) return state
        return ArmState(
            consumedIds = state.consumedIds + notificationId,
            armedAtMs = state.armedAtMs + (notificationId to nowMs)
        )
    }

    /**
     * 是否处于「已武装且未过期」的资格态。
     *
     * 条件全部满足才返回 true：
     * 1. 调用方确认当前在白名单包内（[inWhitelistedPackage]）；
     * 2. 包名经 [PaymentScreenRecognizer.isPaymentPackage] 校验（支持 `:tools` 子进程归一化）；
     * 3. 存在任一 90s 内未过期的武装记录。
     *
     * 注意：这里只返回资格，调用方仍须叠加页面证据 + D3 双证据裁决才能记账。
     */
    fun isArmed(
        state: ArmState,
        nowMs: Long,
        inWhitelistedPackage: Boolean,
        packageName: String
    ): Boolean {
        if (!inWhitelistedPackage) return false
        if (!PaymentScreenRecognizer.isPaymentPackage(packageName)) return false
        return state.armedAtMs.values.any { fresh(it, nowMs) }
    }

    /**
     * 清理过期条目，防止状态无限增长。
     * 已过期的通知同时从 [consumedIds] 与 [armedAtMs] 移除（两者同生命周期）；
     * 仍在窗口内的条目原样保留，未发生变化时直接返回原对象。
     */
    fun expire(state: ArmState, nowMs: Long): ArmState {
        val alive = state.armedAtMs.filterValues { fresh(it, nowMs) }
        if (alive.size == state.armedAtMs.size) return state
        val aliveIds = alive.keys
        return ArmState(
            consumedIds = state.consumedIds.filter { it in aliveIds }.toSet(),
            armedAtMs = alive
        )
    }

    /** 武装是否仍在窗口内；时钟回拨（age < 0）视为未过期，与 ScreenPollPolicy 口径一致。 */
    private fun fresh(armedAtMs: Long, nowMs: Long): Boolean {
        val age = nowMs - armedAtMs
        return age < ARM_WINDOW_MS
    }
}
