package com.azu.bookkeeper.automation.ocr

import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.core.SafeRegex

/** 支付标签只绑定紧跟的数字，最多跨一个换行（货币符号也可能独占一行）。 */
object PaidAmount {
    private val token = SafeRegex.of(
        """(?:实际支付|实付(?:款|金额)?|实际扣款|实扣金额)[ \t:：]*\n?[ \t]*[¥￥]?[ \t]*\n?[ \t]*([0-9][0-9,]*(?:\.[0-9]{1,2})?)(?![0-9.,件个份笔人])"""
    )

    private fun values(text: String): List<Long> {
        if ("实" !in text) return emptyList()
        return token.findAll(text).mapNotNull { Money.parse(it.groupValues[1]) }
            .distinct().take(2).toList()
    }

    fun fen(text: String): Long? = values(text).singleOrNull()?.takeIf { it in 1L until 10_000_000L }

    /** 不能用原价替代明确的零实付，或在多笔实付中猜一个。 */
    fun unsafe(text: String): Boolean {
        val amounts = values(text)
        return amounts.size > 1 || amounts.any { it !in 1L until 10_000_000L }
    }
}
