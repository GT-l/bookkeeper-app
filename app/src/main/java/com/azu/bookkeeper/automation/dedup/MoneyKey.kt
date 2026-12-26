package com.azu.bookkeeper.automation.dedup

import com.azu.bookkeeper.automation.ocr.PaidAmount

import com.azu.bookkeeper.core.Money

/**
 * v1.3.31：静默期金额口径统一（P0-1）。
 *
 * 真机问题：抖音订单页反复提交。根因之一是「同一笔金额」在不同路径上有时是
 * `¥21.60`、有时是 `21.6`、有时是 `21.60 元`，静默期拿字符串直接比，
 * 于是被判成两笔。这里把所有金额先经 [Money.parse] 归一到**分**再比较：
 *
 * - 内部统一存「分」的字符串（`2160`），不再混存元字符串；
 * - 比较时也做双向 parse，兼容历史标记里残留的元字符串；
 * - 任一侧无法解析时**不判为不同**（宁可静默，不可重复记账）。
 *
 * 纯函数，无 Android 依赖，可 JVM 单测。
 */
object MoneyKey {

    /** 从整页文本里找第一个金额并转成「分」；找不到 / 非法返回 null。 */
    fun fenOf(text: String): Long? {
        if (text.isBlank()) return null
        val normalized = com.azu.bookkeeper.automation.ocr.OcrTextNormalizer.normalize(text)
        if (PaidAmount.unsafe(normalized)) return null
        PaidAmount.resolved(normalized)?.let { return it }
        val token = firstToken(PaidAmount.candidateLines(normalized.lines()).joinToString("\n"))
        val fen = Money.parse(token) ?: return null
        // 账单页常用「-¥21.60」表示支出，静默期只关心「是不是同一笔」，取绝对值
        val magnitude = kotlin.math.abs(fen)
        return if (magnitude > 0L) magnitude else null
    }

    /** 静默期标记里存的金额键：统一为分字符串；取不到返回空串。 */
    fun keyOf(text: String): String = fenOf(text)?.toString().orEmpty()

    /** 纯数字串是本项目内部的分键，其余按元金额解析。 */
    private fun toFen(value: String): Long? {
        if (value.all { it.isDigit() }) return value.toLongOrNull()
        return Money.parse(value)?.let { kotlin.math.abs(it) }
    }

    /**
     * 两个金额键是否一致。两边都能解析时按分比较；
     * 否则退回去空白后的字符串比较（历史标记兼容），且**不做大小写/小数补零猜测**。
     */
    fun sameAmount(previous: String, current: String): Boolean {
        val a = previous.trim()
        val b = current.trim()
        if (a.isEmpty() || b.isEmpty()) return true // 证据不足：继续静默
        val oldFen = toFen(a)
        val newFen = toFen(b)
        // 任一侧解析不出来就没有「另一笔」的证据：继续静默，宁可漏记不可错记
        if (oldFen == null || newFen == null) return true
        return oldFen == newFen
    }

    /**
     * 粗提页面里的第一个金额数字，仅用于判断「是不是同一笔」。
     * 纯字符扫描，不用正则（Android 17 ICU 对字符类 `\s` 会抛异常）。
     */
    fun firstToken(text: String): String {
        for (i in text.indices) {
            if (text[i] == '¥' || text[i] == '￥') {
                var end = i + 1
                while (end < text.length &&
                    (text[end].isDigit() || text[end] == '.' || text[end] == ',')
                ) end++
                val s = text.substring(i + 1, end).replace(",", "")
                if (s.any { it.isDigit() }) return s
            }
        }
        // 没有货币符号时，退化为「含小数点的数字串」（如 23.00）
        var i = 0
        while (i < text.length) {
            if (text[i].isDigit()) {
                var j = i
                while (j < text.length && (text[j].isDigit() || text[j] == '.')) j++
                val s = text.substring(i, j)
                if (s.contains('.') && s.length >= 3) return s
                i = j
            } else {
                i++
            }
        }
        return ""
    }
}
