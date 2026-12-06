package com.azu.bookkeeper.automation.learning

/**
 * v1.5.0：已学习页面的自动触发闸门（纯函数，可 JVM 单测）。
 *
 * 「学习」只说明这个页面值得看，不代表每一帧都要记账。真正的打扰控制在这里：
 * 1. **同一笔内容**（页面指纹 + 金额 + 页面上的交易时间）10 分钟内最多触发一次，
 *    防止停留页面上时每 2.5s 轮询都触发；
 * 2. **任意页面**之间至少间隔 6 秒，防止快速切换页面时连弹多张成功卡；
 * 3. 金额、商户、置信度不达标不触发——宁可漏记，也不制造需要用户清理的错账；
 * 4. 反馈抑制（用户点过「记错了」）由调用方在更外层拦截，被抑制的页面不再进入这里。
 */
object LearnedAutoCapturePolicy {

    /** 金额识别有基本置信度，或商户可用时才触发。 */
    const val MIN_CONFIDENCE = 0.6f

    /** 同一「页面 + 金额 + 交易时间」的冷却：10 分钟。 */
    const val SAME_ITEM_COOLDOWN_MS = 10L * 60L * 1000L

    /** 跨页面全局冷却：6 秒。 */
    const val GLOBAL_COOLDOWN_MS = 6L * 1000L

    /** 闸门最多保留的 key 数，避免长时间运行无限增长。 */
    const val GATE_CAPACITY = 128

    /** 明显不是商户名的 UI 文案 / 单字噪声。 */
    private val NOISE_MERCHANTS = setOf(
        "支付", "收款", "付款", "成功", "失败", "完成", "详情", "返回", "关闭",
        "确认", "取消", "全部", "更多", "未知", "商户", "对方"
    )

    fun isUsableMerchant(merchant: String): Boolean {
        val name = merchant.trim()
        if (name.length < 2) return false
        if (name in NOISE_MERCHANTS) return false
        // 纯符号 / 纯数字不当作商户
        return name.any { it.isLetter() || it.code > 0x2E80 }
    }

    /**
     * @param lastTriggerAnyAt 上一次任意页面触发时间（0 表示从未触发）
     * @param lastTriggerForKeyAt 上一次同一笔内容触发时间（0 表示从未触发）
     */
    fun shouldTrigger(
        nowMs: Long,
        lastTriggerAnyAt: Long,
        lastTriggerForKeyAt: Long
    ): Boolean {
        val globalElapsed = elapsed(nowMs, lastTriggerAnyAt)
        val keyElapsed = elapsed(nowMs, lastTriggerForKeyAt)
        return globalElapsed >= GLOBAL_COOLDOWN_MS && keyElapsed >= SAME_ITEM_COOLDOWN_MS
    }

    fun triggerKey(pageHash: String, amountFen: Long, transactionTimeKey: String): String =
        "$pageHash|$amountFen|$transactionTimeKey"

    private fun elapsed(nowMs: Long, lastMs: Long): Long = when {
        lastMs <= 0L -> Long.MAX_VALUE
        nowMs < lastMs -> 0L
        else -> nowMs - lastMs
    }
}
