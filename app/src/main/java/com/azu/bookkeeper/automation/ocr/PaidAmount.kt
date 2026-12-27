package com.azu.bookkeeper.automation.ocr

import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.core.SafeRegex

/** 同一套金额口径供读屏、通知、OCR 和去重使用。只取最高优先级，无实付时不能拿原价补位。 */
object PaidAmount {
    private const val NET = "实际支付金额|实际支付|实付款金额|实付金额|实付款|实付|实际付款|实际扣款|实扣金额|实收金额|实收|优惠后支付|最终支付|实付价"
    private const val FLOW = "付款金额|支付金额|扣款金额|扣费金额|通行费金额|缴费金额|交易金额|收款金额|转账金额|到账金额|消费金额|交易支出|成功付款|已支付|已扣款|已收款|微信支付收款|支付宝到账|收款到账|收款成功|支付成功|付款成功|消费成功|支出"
    // v1.7.9：补「最高减 / 共减 / 共減 / 已减」，防止「最高减¥50」等优惠标签里的数字被当成实付。
    private val other = SafeRegex.of("优惠|原价|商品原价|划线价|市场价|单价|优惠券|优惠金额|已优惠|立减|折扣|减免|红包抵扣|运费|配送费|服务费|余额|可用额度|积分|累计|合计优惠|已省|共省|返现|找零|满减|最高减|共减|共減|共滅|已减")
    private val gross = SafeRegex.of("订单金额|应付金额|商品金额|商品总价|订单总额|商品合计|总价")
    private val number = """([0-9][0-9,]*(?:\.[0-9]{1,2})?)(?![0-9.,件个份笔人%年月日:：/-])"""
    private fun labelled(labels: String) = SafeRegex.of(
        """(?:$labels)[ \t:：]*\n?[ \t]*(?:人民币|RMB|CNY)?[ \t]*[¥￥]?[ \t]*\n?[ \t]*$number"""
    )
    private val aggregate = SafeRegex.of("""(?:累计|合计|共计|总计)(?:收款|到账|支出|消费|支付)|(?:今日|本月)(?:收款|支出|消费)总额""")
    fun isAggregate(line: String) = aggregate.containsMatchIn(line)
    private val net = labelled(NET)
    /** 汇总实付优先于商品行「实付」：1688 同时有「实付¥28.00」（商品小计）与「总实付¥28.50」（含运费）。 */
    private val totalNet = labelled("总实付|总计实付|实付总计|实付合计")
    private val flow = labelled(FLOW)
    private val withCount = SafeRegex.of("""实付[ （(]*共?[0-9]+[件份个][）) ]*[¥￥][ ]*$number""")
    private val signedLine = SafeRegex.of("""(?m)^[ \t]*[+−－-][ \t]*[¥￥]?[ \t]*([0-9][0-9,]*\.[0-9]{1,2})[ \t]*元?[ \t]*$""")
    private val netLabel = SafeRegex.of(NET)
    private val amountOnly = SafeRegex.of("""^[+−－-]?[¥￥]?[ ]*[0-9,.]+[ ]*元?$""")
    private val independent = SafeRegex.of("""(?:[¥￥][ ]*[0-9]|[0-9]元)""")

    /** netFlex 专用：剥掉「（共减¥10.58）」这类优惠括号段，保留括号外的真实金额。 */
    private val discountBracket = SafeRegex.of("""[（(][^）)\n]*(?:减|省)[^）)\n]*[）)]""")
    private val leadingBracket = SafeRegex.of("""^[ \t]*[（(][^）)\n]{0,30}[）)]""")
    private val symbolAmount = SafeRegex.of("""[¥￥][ \t]*$number""")
    private val plainAmountLine = SafeRegex.of("""^[ \t]*(?:人民币|RMB)?[ \t]*$number[ \t]*元?[ \t]*$""")
    private val totalWithSymbol = SafeRegex.of("""合计[ \t:：]*[¥￥][ \t]*$number""")
    private val totalPlain = SafeRegex.of("""^合计[ \t:：]*$number""")
    private val discountPrefix = SafeRegex.of("""^(?:共减|共減|已减|优惠|立减|满减|已省|共省|最高减)[ \t]*[¥￥]?[ \t]*[0-9,.]+[ \t|｜]*""")

    /** 支持跨共减行 / 括号说明取数的实付类标签（顺序即优先级，长标签在前）。 */
    private val flexLabels = listOf(
        "实际支付金额", "实际支付", "实付款金额", "实付金额", "实付款", "实付",
        "实际付款", "实际扣款", "实扣金额", "实收金额", "实收", "优惠后支付",
        "最终支付", "实付价", "成交价", "在线支付"
    )
    private val discountLineWords = listOf("共减", "共減", "共滅", "优惠", "立减", "满减", "已省", "共省", "最高减", "已减")
    private val fieldBoundaryWords = listOf("订单编号", "订单号", "交易单号", "商户单号", "支付方式", "付款方式", "收货", "地址")

    private fun values(pattern: Regex, text: String) = pattern.findAll(text)
        .mapNotNull { Money.parse(it.groupValues[1]) }.distinct().take(2).toList()

    /**
     * 从单行尾部或紧邻后续行（最多 3 行）里取出与实付标签绑定的真实金额。
     * 中间只允许跨「共减 / 优惠说明」行或括号说明，一旦撞到字段边界立即停，绝不跨字段猜数。
     */
    private fun amountNearLabel(lines: List<String>, index: Int, tail: String): Long? {
        fun parseFromSegment(raw: String): Long? {
            val noBracket = discountBracket.replace(raw, " ")
            // 先剥掉「共减¥45.4」等优惠前缀，避免 symbolAmount 把优惠金额 45.4 抢成实付（京东 |共减¥45.4合计183.6）
            val strippedDiscount = discountPrefix.replace(noBracket.trimStart(' ', '\t', '|', '｜'), "").trim(' ', '\t', '|', '｜')
            totalPlain.find(strippedDiscount)?.let { m ->
                if ("合计优惠" !in strippedDiscount) Money.parse(m.groupValues[1])?.let { return if (it > 0L) it else null }
            }
            val withoutDiscountBracket = if (strippedDiscount != noBracket.trim()) strippedDiscount else noBracket
            symbolAmount.find(withoutDiscountBracket)?.let { m ->
                Money.parse(m.groupValues[1])?.let { return if (it > 0L) it else null }
            }
            val trimmed = withoutDiscountBracket.trim(' ', '\t', ':', '：')
            if (trimmed.isNotEmpty() && !trimmed.any { it.code in 0x4E00..0x9FFF }) {
                plainAmountLine.find(trimmed)?.let { m ->
                    Money.parse(m.groupValues[1])?.let { return if (it > 0L) it else null }
                }
            }
            return null
        }

        val cleanedTail = leadingBracket.replace(tail, "")
        parseFromSegment(cleanedTail)?.let { return it }

        // 同行 tail 只有「（共减…）」或空白，或括号外还没拿到金额时，往下看最多 3 行
        val end = minOf(lines.size - 1, index + 3)
        for (j in (index + 1)..end) {
            val rawNext = lines[j].trim()
            if (rawNext.isEmpty() || rawNext == "复制") continue
            if (fieldBoundaryWords.any { it in rawNext }) break
            val stripped = discountBracket.replace(rawNext, " ").trim()
            if (stripped.isEmpty()) {
                if (rawNext.contains("减") || rawNext.contains("省")) continue
                break
            }
            val strippedNoBracket = discountBracket.replace(rawNext, " ").trim()
            if (discountLineWords.any { it in strippedNoBracket } && "合计" !in strippedNoBracket) continue
            parseFromSegment(rawNext)?.let { return it }
            break
        }
        return null
    }

    private fun netFlexValues(text: String): List<Long> {
        val lines = OcrTextNormalizer.normalize(text).lines()
        for (label in flexLabels) {
            val found = ArrayList<Long>()
            for ((i, line) in lines.withIndex()) {
                val idx = line.indexOf(label)
                if (idx < 0) continue
                // 「总实付」里的子串「实付」不在这里重复抓，总实付由 totalNet 统一负责
                if (label == "实付" && idx > 0 && line[idx - 1] == '总') continue
                val tail = line.substring(idx + label.length)
                val value = amountNearLabel(lines, i, tail) ?: continue
                if (value !in found) found.add(value)
                if (found.size >= 2) break
            }
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    /** 受控「合计」兜底：只认「合计 ¥xx」且不含「合计优惠」，全部合计金额一致才采用。 */
    private fun totalFallbackValues(text: String): List<Long> {
        val out = ArrayList<Long>()
        for (line in text.lines()) {
            if ("合计优惠" in line || "优惠合计" in line) continue
            val m = totalWithSymbol.find(line) ?: continue
            val fen = Money.parse(m.groupValues[1]) ?: continue
            if (fen > 0L && fen !in out) out.add(fen)
            if (out.size >= 2) break
        }
        return out
    }

    private fun best(text: String): List<Long> {
        val t = OcrTextNormalizer.normalize(text)
        val totalExact = values(totalNet, t)
        if (totalExact.isNotEmpty()) return totalExact
        val exact = values(net, t)
        if (exact.isNotEmpty()) return exact
        val flex = netFlexValues(t)
        if (flex.isNotEmpty()) return flex
        val paid = values(withCount, t)
        if (paid.isNotEmpty()) return paid
        val amounts = values(flow, if (isAggregate(t)) t.lines().filterNot(::isAggregate).joinToString("\n") else t)
        if (amounts.isNotEmpty()) return amounts
        val totals = totalFallbackValues(t)
        if (totals.isNotEmpty()) return totals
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
