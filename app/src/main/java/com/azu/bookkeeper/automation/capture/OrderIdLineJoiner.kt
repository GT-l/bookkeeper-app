package com.azu.bookkeeper.automation.capture

/**
 * v1.3.37：订单号「标签行 / 值行」归一化（纯函数，可 JVM 单测）。
 *
 * 背景：用户反馈「抖音的订单界面现在也不识别了」。定位到严格单号闸门
 * [StrictOrderId.hasOrderId] 只在**同一行**里找「标签 + 长数字串」；而 OCR / 无障碍
 * 节点常把标签和值拆成相邻两行：
 * ```
 * 订单编号
 * 2024120112345678
 * ```
 * 冻结的 [PaymentScreenRecognizer.hasOrderId] 用「全文 48 字窗口」判定，跨行也能命中，
 * 于是页面被判成 [PaymentScene.DOUYIN_ORDER]；可紧接着的严格闸门按行判定失败 →
 * 「抖音订单号证据不足，跳过提交」→ 表现为「订单页完全不识别」。
 *
 * 修法：本对象**只做文本归一化**——把「单独成行的单号标签」与其后最近一行「长数字串」
 * 拼成同一行，再交给 [StrictOrderId]。不改冻结文件、不猜金额、不产生新候选。
 *
 * 安全边界（宁可漏记不可错记）：
 * - 只认明确的单号标签（与 [StrictOrderId.DEFAULT_HINTS] 同源），标签行本身必须**不含数字**，
 *   杜绝「订单号：2024-12-01」这类把日期当值的拼接；
 * - 值必须是 [MIN_DIGITS] 位以上**连续**数字：真实单号是长数字串，日期 / 手机号 / 金额
 *   不会「紧跟标签行且 6 位连续」；
 * - 标签行与值之间最多跨 2 个空行；未发生拼接时原样返回，绝不重排 / 去重 / 改内容。
 */
object OrderIdLineJoiner {

    /** 与 [StrictOrderId.DEFAULT_HINTS] 同源；长的在前，避免「单号」抢先匹配「订单号」。 */
    private val LABELS = listOf(
        "交易单号", "商户单号", "订单编号", "交易编号", "转账单号", "订单号", "单号"
    )

    /** 连续数字下限，与 [StrictOrderId.MIN_DIGITS] 同源。 */
    private const val MIN_DIGITS = 6

    /** 允许标签行与值行之间跨越的空行上限。 */
    private const val MAX_BLANK_GAP = 2

    /** 归一化。没有可拼接的行时原样返回 [text]。 */
    fun join(text: String): String {
        if (text.isBlank()) return text
        val lines = text.lines()
        val out = ArrayList<String>(lines.size)
        var changed = false
        var i = 0
        while (i < lines.size) {
            val current = lines[i].trim()
            if (current.isNotEmpty() && isStandaloneLabel(current)) {
                var j = i + 1
                var blank = 0
                while (j < lines.size && lines[j].trim().isEmpty() && blank < MAX_BLANK_GAP) {
                    j++
                    blank++
                }
                val next = lines.getOrNull(j)?.trim().orEmpty()
                if (next.isNotEmpty() && hasLongDigitRun(next)) {
                    out.add("$current $next")
                    i = j + 1
                    changed = true
                    continue
                }
            }
            out.add(current)
            i++
        }
        return if (changed) out.joinToString("\n") else text
    }

    /** 整行 = 一个单号标签（可带「：/#/空格」分隔符），且标签之后没有任何数字。 */
    private fun isStandaloneLabel(line: String): Boolean {
        for (label in LABELS) {
            if (!line.startsWith(label)) continue
            val rest = line.substring(label.length).trim()
                .trim('：', ':', '#', '-', '—', ' ', '\u3000')
            if (rest.none { it.isDigit() }) return true
        }
        return false
    }

    /** 行内是否存在 [MIN_DIGITS] 位以上的连续数字。 */
    private fun hasLongDigitRun(line: String): Boolean {
        var run = 0
        for (ch in line) {
            if (ch.isDigit()) {
                run++
                if (run >= MIN_DIGITS) return true
            } else {
                run = 0
            }
        }
        return false
    }
}
