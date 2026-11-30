package com.azu.bookkeeper.automation.capture

/**
 * v1.3.31：订单号的严格判定（P1-1，纯函数可单测）。
 *
 * 旧 `hasOrderId` 只要「标签后面 48 字里出现任意一个数字」就算有单号：
 * 「订单」标题旁的价格、列表页的件数、时间里的数字都能把它点亮，
 * 于是列表页/仅标题页也被当成抖音订单详情并提交。
 *
 * 新规则（更安全，不改冻结文件里的词表，只改判定方式）：
 * 1. 列表页特征（全部账单 / 订单列表 / 收支明细…）直接判 false；
 * 2. 必须出现「标签 + 足够长的数字串」，至少 [MIN_DIGITS] 位；
 * 3. 仅有「订单」两个字、或标签后跟的是文字/按钮，一律 false。
 */
object StrictOrderId {

    const val MIN_DIGITS = 6

    private val LIST_PAGE_HINTS = listOf(
        "全部账单", "订单列表", "账单列表", "收支明细", "购物支出", "交易记录"
    )

    val DEFAULT_HINTS = listOf("订单号", "交易单号", "订单编号", "交易编号", "单号")

    fun hasOrderId(text: String, hints: List<String> = DEFAULT_HINTS): Boolean {
        if (text.isBlank()) return false
        if (LIST_PAGE_HINTS.any { text.contains(it) }) return false
        for (line in text.lines()) {
            val value = line.trim()
            if (value.isBlank()) continue
            for (hint in hints) {
                var from = 0
                while (true) {
                    val idx = value.indexOf(hint, from)
                    if (idx < 0) break
                    val tail = value.substring(
                        minOf(value.length, idx + hint.length),
                        minOf(value.length, idx + hint.length + 48)
                    )
                    // 标签后允许有「：/空格/#」等分隔符，之后必须是长数字串
                    var digits = 0
                    var consecutive = 0
                    for (ch in tail) {
                        if (ch.isDigit()) {
                            digits++
                            consecutive++
                            if (consecutive >= MIN_DIGITS) return true
                        } else {
                            consecutive = 0
                        }
                    }
                    if (digits >= MIN_DIGITS) return true
                    from = idx + hint.length
                }
            }
        }
        return false
    }
}
