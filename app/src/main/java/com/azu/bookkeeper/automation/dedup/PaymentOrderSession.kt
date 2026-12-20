package com.azu.bookkeeper.automation.dedup

import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer
import java.util.concurrent.ConcurrentHashMap

/**
 * v1.6.0：一次付款的「会话」标记。
 *
 * 真机问题（支付宝）：一笔订单在三个页面被各记一次——
 * 1. 支付页面（收银台 / 确认付款）；
 * 2. 支付成功页；
 * 3. 账单详情页（回看订单）。
 *
 * 旧逻辑的漏洞：
 * - [SettledQuiet] 的静默期只按固定秒数（普通支付 12s）算，用户从成功页点进账单详情
 *   往往超过 12s，于是又提交一次；
 * - 库级「金额 + 时间」去重同源只有 5s 窗口，成功页的 billTime 常是识屏时刻、
 *   账单详情页是页面支付时间，两边差几秒到几分钟就漏判；
 * - 同一付款 App 连续看两笔同额账单 / 连买两次同价商品，无法只靠时间区分。
 *
 * 这里用「新一轮支付从收银台（ENTRY）开始」这个结构信号切分：
 * - 看到 ENTRY → 记录本轮支付起点，旧账单不再算「当前这一单」；
 * - 提交过一笔后，同一 App、同一金额在窗口内再次提交 → 判为同一单的后续页面，直接拦截；
 * - 直到下一次 ENTRY 出现才解除，避免把用户真实的第二笔同额消费吞掉。
 */
object PaymentOrderSession {

    /** 同一单跨页面最长认定窗口（10 分钟）；超窗后交给常规去重。 */
    const val SESSION_WINDOW_MS = 10L * 60L * 1000L

    private data class Mark(val at: Long, val money: String)

    private val lastEntryAt = ConcurrentHashMap<String, Long>()
    private val lastSubmit = ConcurrentHashMap<String, Mark>()

    /** 付款 App 包名归一化后是否属于「一次支付会经过多个页面」的 App。 */
    fun isPaymentApp(packageName: String): Boolean {
        val pkg = PaymentScreenRecognizer.normalizePackage(packageName)
        return pkg == PaymentScreenRecognizer.ALIPAY ||
            pkg == PaymentScreenRecognizer.WECHAT ||
            pkg == PaymentScreenRecognizer.UNIONPAY
    }

    private fun key(packageName: String): String =
        PaymentScreenRecognizer.normalizePackage(packageName)

    /** 看到收银台 / 确认付款页：新一轮支付开始。 */
    fun onEntry(packageName: String, now: Long = System.currentTimeMillis()) {
        val k = key(packageName)
        if (k.isBlank() || !isPaymentApp(k)) return
        lastEntryAt[k] = now
    }

    fun lastEntryAt(packageName: String): Long = lastEntryAt[key(packageName)] ?: 0L

    /** 已提交一页：记录本轮金额与时间，后续同额页面视为同一单。 */
    fun markSubmitted(packageName: String, money: String, now: Long = System.currentTimeMillis()) {
        val k = key(packageName)
        if (k.isBlank() || money.isBlank() || !isPaymentApp(k)) return
        lastSubmit[k] = Mark(now, money)
    }

    /**
     * 是否拦截本次提交。
     *
     * @param entryAt 调用方可显式传入本轮起点（库级去重用）；缺省取内存记录。
     */
    fun shouldBlockSameOrder(
        packageName: String,
        money: String,
        now: Long = System.currentTimeMillis(),
        entryAt: Long = lastEntryAt(packageName),
        windowMs: Long = SESSION_WINDOW_MS
    ): Boolean {
        val k = key(packageName)
        if (!isPaymentApp(k)) return false
        val mark = lastSubmit[k] ?: return false
        if (money.isBlank()) return false
        // 新一轮支付开始后，上一轮的标记不再拦截
        if (mark.at < entryAt) return false
        if (now - mark.at >= windowMs) return false
        return MoneyKey.sameAmount(mark.money, money)
    }

    /** 单测 / 测试隔离用。 */
    fun reset() {
        lastEntryAt.clear()
        lastSubmit.clear()
    }
}
