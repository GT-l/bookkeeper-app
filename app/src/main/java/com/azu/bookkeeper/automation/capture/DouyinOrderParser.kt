package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.ocr.UiChromeText
import com.azu.bookkeeper.core.SafeRegex

/**
 * v1.3.28：抖音订单页字段解析（纯 Kotlin，可 JVM 单测）。
 *
 * 用户反馈两件事：
 * 1. 「订单页面要找实付，不能识别到一个数字就认为是价格」——
 *    旧实现在「实付」所在行里取**第一个数字**，于是「实付 共2件 ¥19.90」取到 2，
 *    「实付金额 第1件」取到 1，金额完全错；
 * 2. 「识别到的备注也不对，没有找到正确的商品信息」——
 *    旧实现只给页面补「金额：」「商户：」两行，商品说明从来没进过结构化文本，
 *    备注里自然只剩商户名，或者被抽到订单号、数量这类噪声。
 *
 * 这里把两件事收成一套明确规则，只从**带标签的行**取数，绝不猜版式：
 *
 * - 金额：只认「实付 / 实付金额 / 实付款」等明确终态标签；
 *   数字必须紧跟货币符号，或本身是带小数的金额，或紧贴标签且整行没有量词；
 *   「共N件 / ×N / 数量 / 原价 / 优惠 / 运费 / 小计」一律不当实付。
 * - 商品：只认「商品说明 / 商品名称 / 订单标题 / 购买内容」等标签同行或下一行；
 *   找不到就留空并标记待确认，**不把店铺名、订单号、按钮文案当商品**。
 *
 * 「宁可漏记不可错记」：金额拿不准宁可不补结构化行，让上层走低置信度校对，
 * 也不能把数量当金额直接写进账本。
 */
object DouyinOrderParser {

    data class OrderFields(
        /** 供 `金额：` 结构化行使用的金额字符串，如 `23.00`；空串表示没找到可信金额。 */
        val amountRaw: String = "",
        /** 商户 / 店铺名。 */
        val merchant: String = "",
        /** 商品名 / 购买内容。 */
        val goods: String = "",
        /** 金额或商品没读到可信值时为 true，供上层决定是否需要人工确认。 */
        val needsReview: Boolean = true
    ) {
        val hasAmount: Boolean get() = amountRaw.isNotEmpty()
    }

    /** 明确的「本次实付」标签，优先级最高。 */
    private val FINAL_LABELS = listOf("实付金额", "实付款", "实付")

    /** 次优标签：可能是原价 / 订单总额，只在没有实付标签时才考虑。 */
    private val FALLBACK_LABELS = listOf("应付金额", "支付金额", "订单金额", "合计")

    /** 标签后允许出现的非数字前缀（超过这个长度说明中间夹了别的内容，不能当金额）。 */
    private const val MAX_PREFIX_CHARS = 6

    /** 「数字是数量不是钱」的上下文词。 */
    private val QUANTITY_HINTS = listOf(
        "件", "个", "数量", "×", "x", "笔", "条", "人", "份", "箱", "套", "共", "总计件数"
    )

    /** 金额构成项，不是最终实付。 */
    private val NON_FINAL_HINTS = listOf(
        "原价", "优惠", "运费", "小计", "商品总价", "立减", "折扣", "满减", "抵扣"
    )

    /** 商品信息标签（长的在前，避免「商品」抢先匹配「商品说明」）。 */
    private val GOODS_LABELS = listOf(
        "商品说明", "商品名称", "商品信息", "订单标题", "订单名称",
        "购买内容", "购买商品", "套餐名称", "服务名称", "商品"
    )

    /** 商户 / 店铺标签。 */
    private val MERCHANT_LABELS = listOf("商家", "店铺", "商户", "收款方")

    /** 商品名里不该出现的词：状态、按钮、单号、金额、数量、时间。 */
    private val GOODS_EXCLUDES = listOf(
        "支付成功", "付款成功", "交易完成", "订单完成", "下单成功", "待收货", "待评价",
        "订单号", "订单编号", "交易单号", "单号", "流水号", "支付时间", "下单时间",
        "实付", "应付", "合计", "优惠", "运费", "退款", "查看", "分享", "更多",
        "确认收货", "再次购买", "联系商家", "申请售后", "共", "数量", "付款方式", "支付方式"
    )

    private val AMOUNT_TOKEN = SafeRegex.of("[0-9][0-9,]*(?:\\.[0-9]{1,2})?")
    private val LONG_DIGITS = SafeRegex.of("\\d{7,}")
    /** 金额碎片：`17` / `.9` / `90` / `19.90`。 */
    private val FRAGMENT = SafeRegex.of("[0-9]{1,6}(?:\\.[0-9]{1,2})?|\\.[0-9]{1,2}")
    /** 整行就是一个金额（可带货币符号）。 */
    private val AMOUNT_LINE_ONLY = SafeRegex.of("[0-9][0-9,]*(?:\\.[0-9]{1,2})?元?")

    /** 收件人 / 地址 / 单号 / 数量语境：这些行里的数字不是实付。 */
    private val NON_AMOUNT_CONTEXT = listOf(
        "号", "地址", "收件", "手机", "电话", "件", "个", "共", "姓名",
        "收货", "快递", "物流", "单号", "**", "数量", "限时", "新人", "券后"
    )

    /** 解析订单页文本。lines 顺序必须与页面阅读顺序一致。 */
    fun resolve(lines: List<String>): OrderFields {
        val cleaned = lines.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return OrderFields()
        val amount = findAmount(cleaned)
        val merchant = findMerchant(cleaned)
        val goods = findGoods(cleaned, merchant)
        return OrderFields(
            amountRaw = amount,
            merchant = merchant,
            goods = goods,
            needsReview = amount.isEmpty() || goods.isEmpty()
        )
    }

    /**
     * 金额只从带标签的行里取，且按标签优先级。
     * 返回的是**规范化金额字符串**（无货币符号），不是随便一个数字。
     */
    fun findAmount(lines: List<String>): String {
        for (labels in listOf(FINAL_LABELS, FALLBACK_LABELS)) {
            for ((index, line) in lines.withIndex()) {
                val label = labels.firstOrNull { line.contains(it) } ?: continue
                // 同一行混了「原价 / 优惠 / 运费」且没有货币符号时，无法判断哪个数字是实付，
                // 宁可跳过这一行；带 ¥ 时符号后面的数字就是实付，可以放心取。
                if (NON_FINAL_HINTS.any { line.contains(it) && it != label } &&
                    !line.contains('¥') && !line.contains('￥')
                ) continue
                val amount = amountInLine(line, label)
                    ?: amountInFollowingLines(lines, index)
                    ?: continue
                return amount
            }
        }
        return ""
    }

    /**
     * v1.3.29：「实付」独占一行、金额在下面（真机日志 `…|实付||郭郭 182**9233 号`），
     * 或者 OCR 把 `¥17.9` 拆成 `¥` / `17` / `.9` 三行（日志 `交易完成|¥|17|.9|29|.8`）。
     *
     * 只接受「带货币符号」或「带小数」的可信金额形态；收件人、手机号、地址、
     * 券后价 / 新人价、订单号一律跳过。绝不因为看到一个整数就把它当价格。
     */
    private fun amountInFollowingLines(lines: List<String>, fromIndex: Int): String? {
        val end = minOf(lines.size, fromIndex + 7)
        var index = fromIndex + 1
        while (index < end) {
            val line = lines[index].trim()
            if (UiChromeText.isPromoPriceLine(line)) return null
            if (NON_AMOUNT_CONTEXT.any { line.contains(it) }) return null
            if (LONG_DIGITS.containsMatchIn(line)) return null

            // 形态一：货币符号独占一行，后面跟 1~2 个数字 / 小数碎片
            if (line == "¥" || line == "￥") {
                val merged = buildString {
                    append(line)
                    var cursor = index + 1
                    var count = 0
                    while (cursor < end && count < 2) {
                        val fragment = lines[cursor].trim()
                        if (!FRAGMENT.matches(fragment)) break
                        append(fragment)
                        cursor++
                        count++
                    }
                }
                val token = AMOUNT_TOKEN.find(merged)?.value.orEmpty()
                // 拼出来必须带小数，否则「¥ | 2 | 件」之类会被误认成金额
                if (token.contains('.')) return token.takeIf { isAmountToken(it, line) }
            }
            // 形态二：独立金额行（带货币符号或带小数）
            val token = AMOUNT_TOKEN.find(line)?.value.orEmpty()
            val hasSymbol = line.contains('¥') || line.contains('￥')
            if (token.isNotEmpty() && (hasSymbol || token.contains('.')) &&
                AMOUNT_LINE_ONLY.matches(line.removePrefix("¥").removePrefix("￥").trim())
            ) {
                return token.takeIf { isAmountToken(it, line) }
            }
            index++
        }
        return null
    }

    /**
     * 从「标签 + 值」的行里取金额。
     *
     * 三种可信形态，按可信度排序：
     * 1. `实付 ¥19.90` —— 货币符号后的数字；
     * 2. `实付 19.90` —— 带小数的金额（真实扣款几乎都有小数）；
     * 3. `实付 19` —— 纯整数，但要求标签后没有多余内容、整行没有量词，且不是日期/单号。
     */
    private fun amountInLine(line: String, label: String): String? {
        val tail = line.substringAfter(label, "")
        val symbolIndex = tail.indexOfFirst { it == '¥' || it == '￥' }
        if (symbolIndex >= 0) {
            val afterSymbol = tail.substring(symbolIndex + 1)
            val token = AMOUNT_TOKEN.find(afterSymbol)?.value.orEmpty()
            if (token.isNotEmpty() && afterSymbol.indexOf(token) <= MAX_PREFIX_CHARS) {
                return token.takeIf { isAmountToken(it, line) }
            }
        }
        val matches = AMOUNT_TOKEN.findAll(tail).map { it.value }.toList()
        if (matches.isEmpty()) return null
        // 带小数的优先；「实付 19.90 共2件」里 19.90 会比 2 先被选中
        val decimal = matches.firstOrNull { it.contains('.') }
        if (decimal != null) return decimal.takeIf { isAmountToken(it, line) }
        val first = matches.first()
        // 纯整数：必须紧贴标签（中间没有别的字），且整行没有量词 / 订单号
        val prefix = tail.substringBefore(first)
        if (prefix.length > MAX_PREFIX_CHARS) return null
        if (prefix.any { it.isLetter() }) return null
        if (QUANTITY_HINTS.any { line.contains(it) }) return null
        return first.takeIf { isAmountToken(it, line) }
    }

    /** 单号 / 日期 / 超大额 / 数量词过滤。 */
    private fun isAmountToken(raw: String, line: String): Boolean {
        val cleaned = raw.replace(",", "")
        if (LONG_DIGITS.containsMatchIn(cleaned)) return false
        if (cleaned.length >= 7) return false
        val dot = cleaned.indexOf('.')
        val intDigits = if (dot >= 0) dot else cleaned.length
        if (intDigits >= 7) return false
        if (line.contains("订单号") || line.contains("单号") || line.contains("编号")) return false
        // 「实付 1件」这类，即便标签紧贴也拒绝
        if (!cleaned.contains('.') && QUANTITY_HINTS.any { line.contains(it) }) return false
        return cleaned.any { it.isDigit() }
    }

    /** 商户 / 店铺名。找不到返回空串，不拿页面标题顶替。 */
    fun findMerchant(lines: List<String>): String {
        for (line in lines) {
            val label = MERCHANT_LABELS.firstOrNull { line.startsWith(it) } ?: continue
            val value = line.removePrefix(label).trim()
                .trim('：', ':', ' ', '-', '—')
            if (value.length !in 2..24) continue
            if (value.any { it.isDigit() } && value.length < 4) continue
            if (GOODS_EXCLUDES.any { value.contains(it) }) continue
            if (UiChromeText.isUiChrome(value)) continue
            return value
        }
        return ""
    }

    /**
     * 商品名：只认明确的商品标签（同行值 / 标签下一行）。
     *
     * 抖音订单页的商品标题常常是「无标签的大字号行」，但没有任何 `原文=` 日志能证明
     * 它稳定出现在哪两行之间，因此这里**不猜版式**：找不到标签就留空，由上层标记待确认。
     */
    fun findGoods(lines: List<String>, merchant: String = ""): String {
        for ((index, line) in lines.withIndex()) {
            val label = GOODS_LABELS.firstOrNull { line.startsWith(it) } ?: continue
            val inline = line.removePrefix(label).trim()
                .trim('：', ':', ' ', '-', '—')
            val candidates = listOf(inline, lines.getOrNull(index + 1).orEmpty().trim())
            for (raw in candidates) {
                val value = normalizeGoods(raw, merchant)
                if (value.isNotEmpty()) return value
            }
        }
        return ""
    }

    private fun normalizeGoods(raw: String, merchant: String): String {
        var value = raw.trim().trim('：', ':', '-', '—', '·', '|', '，', ',').trim()
        if (value.length !in 2..40) return ""
        if (value.none { it.isLetter() }) return ""       // 「共2件」、纯数字
        if (LONG_DIGITS.containsMatchIn(value)) return ""
        if (GOODS_EXCLUDES.any { value.contains(it) }) return ""
        if (UiChromeText.isUiChrome(value)) return ""
        if (value.any { it == '¥' || it == '￥' }) return ""
        // 「商品名 ×2」剥掉数量尾巴。必须后面跟数字才剥，
        // 否则「Apple Box」里的 x 会被误当成乘号，把商品名截成「Apple Bo」。
        val times = value.indexOfFirst { it == '×' || it == 'x' }
        if (times > 1 && value.getOrNull(times + 1)?.isDigit() == true) {
            value = value.substring(0, times).trim()
        }
        if (merchant.length >= 2 && value.startsWith(merchant)) return ""
        if (value.length !in 2..40) return ""
        return value
    }
}
