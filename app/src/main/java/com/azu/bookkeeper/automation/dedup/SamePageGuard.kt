package com.azu.bookkeeper.automation.dedup

import com.azu.bookkeeper.core.normalizeRemark

/**
 * v1.3.27 · 受「同一笔转账 / 付款被重复识别」问题约束：无交易时间页面的短窗守卫。
 *
 * 已有三层去重（内存精确键 → 库级精确键 → ±2s 跨源窗口）都建立在**页面能读到交易时间**
 * 的前提上。微信的「支付成功 / 转账成功」结果页恰好没有交易时间，`billTime` 只能落成
 * 识屏时刻：用户退出再进来、或者主动扫描又扫到同一屏，就得到一个全新的去重键，
 * 同一笔被记成两笔（用户反馈的「同一笔转账重复识别」）。
 *
 * 这里补第四层，条件刻意收得很窄：
 * - **只在页面读不到交易时间时启用**（读得到就走精确键，多一层只会扩大误挡面）；
 * - 指纹 = 金额 + 归一化商户名 + 场景，**不含时间**，因此 OCR 抖动不影响；
 * - 窗口 5 分钟，超窗即视为新的一笔（用户真在同一家连买两次，5 分钟内自己也能发现）；
 * - 商户名或金额缺失时直接返回空指纹，**不参与判重**（否则会退化成「同金额即重复」）。
 *
 * 「宁可漏记不可错记」：这里漏掉的那一笔，用户还有轻提示和手动补记两条路；
 * 多记的那一笔会直接污染账本，且用户很难发现。
 */
object SamePageGuard {

    /** 同一屏内容的判重窗口。 */
    const val WINDOW_MS = 5L * 60L * 1000L

    /** 内存表上限，防止长时间运行后无限增长。 */
    const val MAX_TRACKED = 200

    /**
     * 页面指纹。任一要素缺失返回空串（= 不参与判重）。
     */
    fun signature(amountFen: Long?, remark: String, scene: String?): String {
        if (amountFen == null || amountFen <= 0L) return ""
        val merchant = remark.normalizeRemark()
        // 单字 / 纯符号的「商户」和页面标题没有区别，不能拿它当判重依据
        if (merchant.length < 2) return ""
        val sceneKey = scene.orEmpty().trim()
        return "$amountFen|$merchant|$sceneKey"
    }

    /** 距上次看到同一屏不足 [windowMs] 即判为同一笔。 */
    fun shouldBlock(previousAtMillis: Long?, nowMillis: Long, windowMs: Long = WINDOW_MS): Boolean {
        if (previousAtMillis == null || previousAtMillis <= 0L) return false
        val elapsed = nowMillis - previousAtMillis
        // 时钟回拨（elapsed < 0）时按「刚见过」处理，不能因此放行
        return elapsed < windowMs
    }
}
