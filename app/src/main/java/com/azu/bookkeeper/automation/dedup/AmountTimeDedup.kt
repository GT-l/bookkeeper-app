package com.azu.bookkeeper.automation.dedup

import com.azu.bookkeeper.core.DateTimeUtils

/**
 * v1.3.35：同一订单跨界面重复识别的判重（金额 + 交易时间，刻意不含备注）。
 *
 * 真机场景（用户工单）：同一笔订单在三个界面各识别一次，却被记成三笔——
 * 1. 付款时（收银台 / ENTRY）：旧逻辑不提交，但缓存金额商户；
 * 2. 付款结束（成功页 / SUCCESS）：有页面交易时间时用它，没有时用识屏时刻；
 * 3. 回看订单（账单详情 / DETAIL）：用页面「支付时间」。
 *
 * 为什么现有去重漏判：
 * - 精确键 = 账本 + 秒级时间 + 金额 + 账户 + **归一化备注**；
 * - 时间窗（非短信 ±2s）仍要求商户前缀一致；
 * - 成功页与详情页的备注抽取不同（一个「商户名」、一个「商户全称」），
 *   且成功页无交易时间时 billTime 是识屏时刻、详情页是页面支付时间，两者常差数秒 →
 *   两个键都不命中 → 同一笔入库两次。
 *
 * 本判据只认「金额 + 交易时间」，备注不确定时也能判重，正是用户要求的口径：
 * 「时间相同金额相同在库里也应该做判定」。纯函数、只做肯定判重，不改冻结词表。
 *
 * 误伤防护：
 * - 金额必须 > 0；交易时间必须能解析（否则无法证明是同一笔）；
 * - 时间窗口按秒级比较，且要求页面交易时间或识屏时刻落在同一秒 / 相邻秒；
 * - 命中后由调用方走「校对 / 轻提醒」分支，不直接静默丢弃，用户可纠正。
 */
object AmountTimeDedup {

    /**
     * 相邻秒容差（v1.3.40 从 1s 扩到 60s）。
     *
     * 扩窗原因（消费 App 订单详情页与支付 App 成功页的跨源去重）：
     * 以前只考虑同一笔在「成功页 → 账单详情页」间的秒级差（两页 billTime 都是页面上的支付时间），
     * 1s 足够。现在要覆盖「微信/支付宝成功页（billTime=页面支付时间）→ 美团/饿了么/滴滴订单详情页
     * （billTime=识屏时刻，用户切回消费 App 才触发）」这个长时序，正常间隔 10~60s。
     *
     * 为什么 60s 是安全上限：
     * - 消费 App 订单详情页几乎必然带「下单时间 / 支付时间 / 交易时间」字段
     *   （ConsAppOrderRecognizer 的订单号硬闸已保证这一点），走 transactionTimeKey 后
     *   billTime 与支付 App 成功页同为页面上的真实时间，差在 ±秒级；
     * - 仅在极端情况（页面时间字段被自绘遮挡、OCR 未覆盖）才退化为识屏时刻；
     * - 60s 内同额同账本的两笔真实消费概率极低（60s 内连付两笔且金额完全相同）。
     */
    const val ADJACENT_SECONDS = 60L

    /** v1.4.8（S-05）：同源（例如微信成功页 → 微信账单详情）只需窄窗口。 */
    const val SAME_SOURCE_SECONDS = 5L

    /**
     * v1.4.8（S-05）：同源 5s / 跨源 60s。
     * 60s 是为「支付 App 成功页 → 消费 App 订单详情页」的长时序预留的；
     * 同一捕获源的两页时间字段本就一致，放宽到 60s 只会扩大误伤面。
     */
    fun windowFor(sameSource: Boolean): Long =
        if (sameSource) SAME_SOURCE_SECONDS else ADJACENT_SECONDS

    /**
     * 金额分 + 秒级交易时间是否指向同一笔。
     * 时间用秒级截断比较，避免毫秒抖动；允许相邻秒覆盖跨界面时间源差异。
     */
    fun isSameBill(
        storedAmountFen: Long,
        storedBillTimeMillis: Long,
        currentAmountFen: Long?,
        currentBillTimeMillis: Long?,
        windowSeconds: Long = ADJACENT_SECONDS
    ): Boolean {
        val amount = currentAmountFen ?: return false
        val time = currentBillTimeMillis ?: return false
        if (storedAmountFen <= 0L || storedBillTimeMillis <= 0L) return false
        if (amount != storedAmountFen) return false
        val storedSecond = DateTimeUtils.truncateToSecond(storedBillTimeMillis) / 1000L
        val currentSecond = DateTimeUtils.truncateToSecond(time) / 1000L
        return kotlin.math.abs(storedSecond - currentSecond) <= windowSeconds
    }

    /** 供 DAO 区间查询使用：秒级起止（含相邻秒容差），转回毫秒。 */
    fun queryRange(
        billTimeMillis: Long,
        windowSeconds: Long = ADJACENT_SECONDS
    ): Pair<Long, Long> {
        val second = DateTimeUtils.truncateToSecond(billTimeMillis) / 1000L
        return (second - windowSeconds) * 1000L to (second + windowSeconds) * 1000L
    }
}
