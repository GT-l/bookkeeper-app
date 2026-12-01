package com.azu.bookkeeper.automation.capture

/**
 * D9：采集重试闸门（纯函数，无状态）。
 *
 * 调用方每轮帧到来时先问 [allowed]（状态 + 白名单硬闸），再问 [shouldRetry]
 * （叠加连续失败退避）。ARMED 返回 false 表示**不允许 OCR 重试**，调用方只做
 * 轻量文本检查；IDLE / 非白名单 / COOLDOWN 一律不做 OCR。这是「宁可漏记不可错记」
 * 在耗电侧的落地：非支付场景不烧推理，失败时不空转。
 *
 * 退避直接转发冻结对象 [OcrFailureBackoff.intervalFor]，不复制阈值、不修改它。
 * 不猜金额、不读页面文本；[palette] 仅作签名占位，绝不作为重试依据。
 */
object CaptureRetryPolicy {

    private const val STATE_IDLE = "IDLE"
    private const val STATE_ARMED = "ARMED"
    private const val STATE_CAPTURING = "CAPTURING"

    /**
     * 状态与白名单硬闸。只有 CAPTURING 且位于支付白名单包内才允许 OCR 重试。
     *
     * @param palette 预留给调用方传当前页面词表线索；重试决策不依赖任何页面文本，
     *                避免把广告 / 诱导文案当成重试依据。
     * @param consecutiveFailures 保留在签名中便于调用方统一传参；时间退避由 [shouldRetry] 判定。
     */
    fun allowed(
        stateName: String,
        inWhitelistedPackage: Boolean,
        consecutiveFailures: Int,
        vararg palette: String
    ): Boolean {
        if (stateName == STATE_IDLE) return false
        if (!inWhitelistedPackage) return false
        if (stateName == STATE_ARMED) return false
        return stateName == STATE_CAPTURING
    }

    /**
     * 是否真的发起本轮 OCR 重试：先过硬闸，再按连续失败次数退避。
     * `nowMs - lastRetryAtMs >= intervalFor(consecutiveFailures)` 才放行；
     * 时钟倒退（负间隔）一律拒绝。
     */
    fun shouldRetry(
        stateName: String,
        inWhitelistedPackage: Boolean,
        consecutiveFailures: Int,
        lastRetryAtMs: Long,
        nowMs: Long
    ): Boolean {
        if (!allowed(stateName, inWhitelistedPackage, consecutiveFailures)) return false
        val elapsed = nowMs - lastRetryAtMs
        return elapsed >= nextBackoffMs(consecutiveFailures)
    }

    /** 退避间隔完全复用冻结对象，不自行维护阈值。 */
    fun nextBackoffMs(consecutiveFailures: Int): Long =
        OcrFailureBackoff.intervalFor(consecutiveFailures)
}
