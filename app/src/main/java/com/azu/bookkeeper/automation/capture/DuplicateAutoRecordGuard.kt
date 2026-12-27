package com.azu.bookkeeper.automation.capture

import java.util.concurrent.ConcurrentHashMap

/**
 * v1.7.10：同页重复自动入账冷却（页面没有交易时间时）。
 *
 * 为什么需要：红包 / 转账领取页不写交易时间，`billTime` 只能落成识屏时刻，
 * 订单键（包名 + 金额 + 分钟）每次识屏都不同，入库层 ReceiptMatch 也按时间比对不上。
 * 用户离开页面几分钟再回来（或后台清理后重进），同一页就又自动记一笔——
 * 真机实测同一个 66.00 红包在 13:18:35 与 13:22:04 各记了一次。
 *
 * 做法：用「包名 + 金额 + 展示备注」这种与时间无关的稳定键做冷却。
 * 备注为空（拿不到对方昵称 / 商户）时不启用，避免把同价不同单的真实交易一起挡掉；
 * 命中冷却一律静默丢弃，符合「宁可漏记不可错记」。
 */
object DuplicateAutoRecordGuard {

    /** 实测同一红包两次入账间隔 3.5 分钟，冷却窗必须大于该间隔。 */
    const val COOLDOWN_MS = 600_000L

    private const val MAX_ENTRIES = 128

    private val recordedAt = ConcurrentHashMap<String, Long>()

    /** 稳定键；金额无效或备注为空时返回 null（不启用冷却）。 */
    fun key(pkg: String, amountFen: Long?, remark: String): String? {
        if ((amountFen ?: 0L) <= 0L) return null
        val page = remark.filterNot { it.isWhitespace() }
        if (page.isBlank()) return null
        val normalizedPkg = PaymentScreenRecognizer.normalizePackage(pkg)
        return "$normalizedPkg|amt:$amountFen|remark:${page.take(32)}"
    }

    fun shouldSkip(key: String?, nowMs: Long): Boolean {
        if (key == null) return false
        val lastAt = recordedAt[key] ?: return false
        return nowMs - lastAt < COOLDOWN_MS
    }

    fun markRecorded(key: String?, nowMs: Long) {
        if (key == null) return
        recordedAt[key] = nowMs
        if (recordedAt.size > MAX_ENTRIES) {
            recordedAt.entries.removeIf { nowMs - it.value > COOLDOWN_MS }
        }
    }

    /** 仅测试用：清空进程内冷却表，避免用例之间互相影响。 */
    internal fun resetForTest() = recordedAt.clear()
}
