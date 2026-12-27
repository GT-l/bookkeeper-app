package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.SafeRegex

/**
 * v1.7.9：账单交易时间解析（不改动冻结的 PaymentScreenRecognizer）。
 *
 * 为什么需要：冻结的 `transactionTimeKey` 第 2 步会抓「整页第一个日期时间」。
 * 携程门票详情页（无支付时间标签）页面写着使用日期「2026-01-02星期五」，
 * 旧逻辑把入园有效期当成账单交易时间；这还连带影响 SettledQuiet 的「时间不同即另一笔」判断。
 *
 * 规则：
 * 1. 优先带明确交易时间标签的行（支付/付款/转账/交易/扣款/下单时间等）；
 * 2. 全文兜底时跳过「有效期 / 使用日期 / 入园 / 入住 / 离店 / 出行日期 / 预约 / 星期」等
 *    非交易时间所在行；找不到可靠交易时间一律返回空串（由调用方用识屏时间兜底），
 *    绝不拿门票使用有效期冒充交易时间。
 */
object ReceiptTimeResolver {

    private val labelTokens = listOf(
        "支付时间", "付款时间", "转账时间", "收款时间", "交易时间", "到账时间",
        "创建时间", "下单时间", "发生时间", "扣款时间", "支付日期", "交易日期"
    )
    private val nonTransactionLineWords = listOf(
        "有效期", "使用日期", "使用期限", "入园", "入住", "离店", "出行日期",
        "预约", "星期", "营业时间", "有效日期", "核销日期"
    )
    // v1.7.10：OCR 常把「2026年12月22日20:30:05」识成日与时刻之间没有空格，
    // 旧正则要求至少一个空白，时间退化成纯日期（账单落成 00:00:00，备注里还粘着日期）。
    private val timeToken = SafeRegex.of(
        """20\d{2}[-/年]\d{1,2}[-/月]\d{1,2}日?(?:[ \t\u00a0\u3000]*\d{1,2}:\d{2}(?::\d{2})?)?"""
    )

    fun transactionTimeKey(text: String): String {
        if (text.isBlank()) return ""
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        for (line in lines) {
            if (labelTokens.none { it in line }) continue
            if (nonTransactionLineWords.any { it in line } && labelTokens.none { line.startsWith(it) }) continue
            val token = timeToken.find(line)?.value?.trim().orEmpty()
            if (token.isNotBlank()) return token
        }
        for (line in lines) {
            if (nonTransactionLineWords.any { it in line }) continue
            val token = timeToken.find(line)?.value?.trim().orEmpty()
            if (token.isNotBlank()) return token
        }
        return ""
    }

    fun transactionTimeMillis(text: String): Long? {
        val key = transactionTimeKey(text)
        if (key.isBlank()) return null
        return runCatching { DateTimeUtils.parseFlexible(key) }.getOrNull()
    }
}
