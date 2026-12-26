package com.azu.bookkeeper.automation.ocr

import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.core.SafeRegex

/** 同一套金额口径供读屏、通知、OCR 和去重使用。只取最高优先级，无实付时不能拿原价补位。 */
object PaidAmount {
    private const val NET = "实际支付金额|实际支付|实付款金额|实付金额|实付款|实付|实际付款|实际扣款|实扣金额|实收金额|实收|优惠后支付|最终支付|实付价"
    private const val FLOW = "付款金额|支付金额|扣款金额|扣费金额|通行费金额|缴费金额|交易金额|收款金额|转账金额|到账金额|消费金额|交易支出|成功付款|已支付|已扣款|已收款|微信支付收款|支付宝到账|收款到账|收款成功|支付成功|付款成功|消费成功|支出"
    private val other = SafeRegex.of("优惠|原价|商品原价|划线价|市场价|单价|优惠券|优惠金额|已优惠|立减|折扣|减免|红包抵扣|运费|配送费|服务费|余额|可用额度|积分|累计|合计优惠|已省|共省|返现|找零|满减")
    private val gross = SafeRegex.of("订单金额|应付金额|商品金额|商品总价|订单总额|商品合计|总价")
    private val number = """([0-9][0-9,]*(?:\.[0-9]{1,2})?)(?![0-9.,件个份笔人%年月日:：/-])"""
    private fun labelled(labels: String) = SafeRegex.of(
        """(?:$labels)[ \t:：]*\n?[ \t]*(?:人民币|RMB|CNY)?[ \t]*[¥￥]?[ \t]*\n?[ \t]*$number"""
    )
    private val aggregate = SafeRegex.of("""(?:累计|合计|共计|总计)(?:收款|到账|支出|消费|支付)|(?:今日|本月)(?:收款|支出|消费)总额""")
    fun isAggregate(line: String) = aggregate.containsMatchIn(line)
    private val net = labelled(NET)
    private val flow = labelled(FLOW)
    private val withCount = SafeRegex.of("""实付[ （(]*共?[0-9]+[件份个][）) ]*[¥￥][ ]*$number""")
    private val signedLine = SafeRegex.of("""(?m)^[ \t]*[+−－-][ \t]*[¥￥]?[ \t]*([0-9][0-9,]*\.[0-9]{1,2})[ \t]*元?[ \t]*$""")
    private val netLabel = SafeRegex.of(NET)
    private val amountOnly = SafeRegex.of("""^[+−－-]?[¥￥]?[ ]*[0-9,.]+[ ]*元?$""")
    private val independent = SafeRegex.of("""(?:[¥￥][ ]*[0-9]|[0-9]元)""")

    private fun values(pattern: Regex, text: String) = pattern.findAll(text)
        .mapNotNull { Money.parse(it.groupValues[1]) }.distinct().take(2).toList()

    private fun best(text: String): List<Long> {
        val exact = values(net, text)
        if (exact.isNotEmpty()) return exact
        val paid = values(withCount, text)
        if (paid.isNotEmpty()) return paid
        val amounts = values(flow, if (isAggregate(text)) text.lines().filterNot(::isAggregate).joinToString("\n") else text)
        if (amounts.isNotEmpty()) return amounts
        return values(signedLine, candidateLines(text.lines()).joinToString("\n"))
    }

    /** 沿用精确标签接口，不允许数量抢占金额。 */
    fun fen(text: String): Long? = values(net, text).singleOrNull()?.takeIf { valid(it) }
    private fun valid(fen: Long) = fen in 1L until 10_000_000L
    fun resolved(text: String): Long? = best(text).singleOrNull()?.takeIf { valid(it) }

    fun unsafe(text: String): Boolean {
        val amounts = best(text)
        return amounts.size > 1 || amounts.any { !valid(it) }
    }

    /** 清除非交易金额及其独占下一行的值，保留原文用于提炼备注。 */
    fun candidateLines(lines: List<String>): List<String> {
        val discounted = lines.any { other.containsMatchIn(it) || netLabel.containsMatchIn(it) }
        fun ignored(line: String) = isAggregate(line) || other.containsMatchIn(line) || (discounted && gross.containsMatchIn(line))
        return lines.filterIndexed { index, line ->
            !ignored(line) && !(index > 0 && amountOnly.matches(line) &&
                ignored(lines[index - 1]) && !independent.containsMatchIn(lines[index - 1]))
        }
    }
}
