package com.azu.bookkeeper.core

/**
 * 日志/文本脱敏纯函数。
 *
 * 所有正则一律走 [SafeRegex.of]，避免在类初始化期因 ROM 差异抛
 * PatternSyntaxException 导致引用类即崩溃。
 *
 * 处理顺序很关键：
 * 1. 先判「密码」关键词整行丢弃，防止敏感信息以任何形式残留；
 * 2. 再脱敏带小数的金额；
 * 3. 最后脱敏 11 位以上连续数字（手机号 / 银行卡号）。
 *
 * 商户名称保留原文——支付排查需要按商户名核对。
 */
object Redactor {

    /** 带小数点的金额数字串：¥12.34 / 12.34 元 → ¥** / ** 元。 */
    private val DECIMAL_AMOUNT = SafeRegex.of("\\d+\\.\\d+")

    /** 连续 11 位以上数字（手机号 / 银行卡号）：保留前 3 后 4，中间打码。 */
    private val LONG_DIGITS = SafeRegex.of("\\d{11,}")

    /** 命中即整行丢弃的敏感关键词。 */
    private const val PASSWORD_KEYWORD = "密码"

    /**
     * 单行脱敏。命中密码关键词时返回空串，调用方应跳过写入。
     */
    fun redact(line: String): String {
        // 1. 密码整行过滤，必须最先做
        if (line.contains(PASSWORD_KEYWORD)) return ""

        // 2. 金额：只替换数字串，保留 ¥/￥ 与「元」等上下文
        val withoutAmount = DECIMAL_AMOUNT.replace(line, "**")

        // 3. 手机号 / 银行卡号：前 3 后 4，中间按长度打码
        return LONG_DIGITS.replace(withoutAmount) { match ->
            val digits = match.value
            digits.take(3) + "*".repeat(digits.length - 7) + digits.takeLast(4)
        }
    }

    /**
     * 多行逐行脱敏，丢弃空行（含被过滤的密码行），以 \n 重新拼接。
     */
    fun redactAll(text: String): String =
        text.lineSequence()
            .map(::redact)
            .filter { it.isNotEmpty() }
            .joinToString("\n")
}
