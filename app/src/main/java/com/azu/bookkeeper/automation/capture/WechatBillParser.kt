package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.ocr.OcrLine
import com.azu.bookkeeper.automation.ocr.OcrTextNormalizer
import com.azu.bookkeeper.automation.ocr.PageChromeFilter
import com.azu.bookkeeper.automation.ocr.UiChromeText
import com.azu.bookkeeper.core.SafeRegex
import kotlin.math.abs

/**
 * v1.3.26 · 受微信账单适配模块约束：微信账单 / 凭证页的版面解析器。
 *
 * 真机版式（用户原文与截图一致）：
 * ```
 *        [LOGO 图形]
 *           喜茶                 ← 居中一行，真实商户
 *         支付成功               ← 居中状态词
 *         -¥28.00               ← 居中金额
 *   商品        芝士葡萄
 *   商户全称    深圳喜茶餐饮管理有限公司   ← 全称，不是展示商户
 *   支付方式    招商银行储蓄卡(1234)
 *   交易单号    4200002...
 * ```
 * 旧实现按「行序 / 关键词”抓商户，必然抓到左对齐的标签值或收单机构。
 *
 * 提取优先级（命中即停）：
 * 1. **P0 居中带**（有坐标）：宽度 W 内 |cx - W/2| < W*0.15，按 y 升序，
 *    跳过状态词 / 金额 / 时间 / 标签 / 通道名，取第一行。
 * 2. **P0 金额上溯**（无坐标，或居中带无命中）：以金额行为锚点，先向上找，
 *    再向下找（兼容金额在商户上方的版式），跳过状态 / 金额 / 时间 / 黑名单 / 标签。
 * 3. **P1 标签兜底**：`商户全称 / 商家 / 店铺名称`，同行有值取同行，否则向下 ≤3 行。
 * 4. **P2 未知**：返回 null，由调用方决定「不自动入账 / 待确认」，绝不回填通道名。
 *
 * 通道名黑名单（任何优先级下都排除，只允许进 [MerchantResult.channel]）：
 * 财付通、网联、银联、微信支付、支付宝、快钱、易宝、拉卡拉、通联、汇付天下、
 * 含「银行」字样的名称、「支付服务」「安全支付」。
 *
 * 纯函数，无 Android 依赖，可直接喂样本单测。
 */
object WechatBillParser {

    /**
     * @param lines 归一化后的纯文本行（顺序与页面阅读顺序一致）
     * @param layout OCR 带坐标的行；为空时自动降级为「金额上溯」
     */
    data class MerchantResult(
        val name: String,
        val fullName: String = "",
        val channel: String = "",
        val source: String,
        val needsReview: Boolean = false
    )

    /** 受微信账单适配模块约束：解析入口。永不返回通道名当商户。 */
    fun resolve(lines: List<String>, layout: List<OcrLine> = emptyList()): MerchantResult {
        val normalizedLines = lines.map { OcrTextNormalizer.normalize(it).trim() }.filter { it.isNotEmpty() }
        val normalizedLayout = layout.mapNotNull { line ->
            val text = OcrTextNormalizer.normalize(line.text).trim()
            if (text.isEmpty()) null else line.copy(text = text)
        }
        val fullName = fullNameOf(normalizedLines)
        val channel = channelOf(normalizedLines)

        // P0-a：居中带（有坐标才有意义）
        byCenterBand(normalizedLayout)?.let {
            return MerchantResult(it, fullName, channel, "centerBand")
        }
        // P0-b：金额上溯 / 下探
        aboveAmount(normalizedLines)?.let {
            return MerchantResult(it, fullName, channel, "aboveAmount")
        }
        // P1：显式标签兜底
        byLabel(normalizedLines)?.let {
            return MerchantResult(it, fullName, channel, "labelFallback")
        }
        // P2：未知，不回填任何通道名
        return MerchantResult("", fullName, channel, "none", needsReview = true)
    }

    // ---------- P0-a 居中带 ----------

    private fun byCenterBand(layout: List<OcrLine>): String? {
        if (layout.size < 2) return null
        val width = layout.maxOf { it.right }.coerceAtLeast(layout.maxOf { it.centerX * 2 })
        if (width <= 0) return null
        val band = width * CENTER_BAND_RATIO
        val centered = layout.asSequence()
            .filter { abs(it.centerX - width / 2.0) < band }
            .sortedBy { it.top }
            .toList()
        for ((index, line) in centered.withIndex()) {
            val text = line.text.trim()
            if (!isMerchantCandidate(text) || isStatusLine(text) || isAmountLine(text)) continue
            // 英文商户常被拆成两行居中（Apple Distribution International / limited）
            val next = centered.getOrNull(index + 1)?.text?.trim().orEmpty()
            if (isLatinName(text) && isLatinName(next) && isMerchantCandidate("$text $next")) {
                return "$text $next"
            }
            return text
        }
        return null
    }

    private fun isLatinName(value: String): Boolean =
        value.length in 2..MAX_NAME_LENGTH &&
            value.none { it.code in 0x4E00..0x9FFF } &&
            value.any { it.isLetter() } &&
            value.all { it.isLetterOrDigit() || it.isWhitespace() || it in ".-&'()" }

    // ---------- P0-b 金额上溯 ----------

    private fun aboveAmount(lines: List<String>): String? {
        val amountIndex = lines.indexOfFirst { isAmountLine(it) }
        if (amountIndex < 0) return null
        // 先向上：多数版式商户在金额上方
        for (index in amountIndex - 1 downTo maxOf(0, amountIndex - LOOK_UP_LINES)) {
            val text = lines[index]
            // 标签行（「商户 喜茶」/「Payee: Apple Store」）取标签值，不取整行
            labelledValueOf(text)?.let { if (isMerchantCandidate(it)) return it }
            if (!isCandidateAt(text)) continue
            return text
        }
        // 再向下：样本2 这类「支付成功 / 金额 / 商户名」版式
        for (index in amountIndex + 1..minOf(lines.lastIndex, amountIndex + LOOK_DOWN_LINES)) {
            val text = lines[index]
            labelledValueOf(text)?.let { if (isMerchantCandidate(it)) return it }
            if (isLabelLine(text)) break
            if (!isCandidateAt(text)) continue
            return text
        }
        return null
    }

    /** 从「标签 + 值」的行里取标签值；不是标签行返回 null。 */
    private fun labelledValueOf(text: String): String? {
        val value = LABEL_WITH_VALUE.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        return value.takeIf { it.isNotBlank() && it != text }
    }

    private fun isCandidateAt(text: String): Boolean =
        !isStatusLine(text) && !isAmountLine(text) && !isTimeLine(text) &&
            !isLabelLine(text) && !isNoiseLine(text) && isMerchantCandidate(text)

    // ---------- P1 标签兜底 ----------

    private fun byLabel(lines: List<String>): String? {
        for ((index, line) in lines.withIndex()) {
            val labelled = LABEL_WITH_VALUE.find(line)?.groupValues?.getOrNull(1)?.trim()
            if (!labelled.isNullOrBlank() && isMerchantCandidate(labelled)) return labelled
            // 只有「商户类」标签才允许向下取值；支付方式 / 收单机构 / 单号 一律跳过
            if (!isMerchantLabelLine(line)) continue
            for (offset in 1..LABEL_LOOK_DOWN) {
                val value = lines.getOrNull(index + offset)?.trim().orEmpty()
                if (value.isEmpty()) continue
                // 下一行又是标签（付款金额 / 交易时间 / 订单号）说明当前标签没有值，停止下探
                if (isLabelLine(value)) break
                if (!isMerchantCandidate(value)) break
                return value
            }
        }
        return null
    }

    private fun fullNameOf(lines: List<String>): String {
        for ((index, line) in lines.withIndex()) {
            if (!line.contains("商户全称") && !line.contains("商户名称")) continue
            LABEL_WITH_VALUE.find(line)?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.length >= 2 }?.let { return it }
            val first = lines.getOrNull(index + 1)?.trim().orEmpty()
            if (first.length >= 2) {
                // 英文公司名常被拆成两行：Apple Distribution International / limited
                val second = lines.getOrNull(index + 2)?.trim().orEmpty()
                if (isLatinName(first) && isLatinName(second) && "$first $second".length <= MAX_NAME_LENGTH) {
                    return "$first $second"
                }
                return first
            }
        }
        return ""
    }

    private fun channelOf(lines: List<String>): String {
        for ((index, line) in lines.withIndex()) {
            if (!PAYMENT_CHANNEL_LABEL.containsMatchIn(line)) continue
            CHANNEL_WITH_VALUE.find(line)?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.length >= 2 }?.let { return it }
            lines.getOrNull(index + 1)?.trim()?.takeIf { it.length >= 2 }?.let { return it }
        }
        return ""
    }

    // ---------- 行分类 ----------

    /** 受微信账单适配模块约束：能否作为商户展示名。 */
    fun isMerchantCandidate(text: String): Boolean {
        val value = text.trim()
        if (value.length !in 2..MAX_NAME_LENGTH) return false
        if (value.all { it.isDigit() }) return false
        if (CHANNEL_BLACKLIST.any { value.contains(it) }) return false
        if (LABEL_FRAGMENTS.any { value == it }) return false
        if (UI_WORDS.any { value == it }) return false
        if (!value.any { it.isLetter() || it.code in 0x4E00..0x9FFF }) return false
        // 带货币符号 / 以字段标签开头（「付款金额 ¥128.50」）都不是商户名
        if (value.contains("¥") || value.contains("￥")) return false
        if (LABEL_EXACT.any { value.startsWith(it) }) return false
        // v1.3.27：页脚署名 / 营销位 / 客服入口 / 条款链接都不是商户（Umi-OCR 忽略区域思路）
        if (PageChromeFilter.isChrome(value)) return false
        // v1.3.29：提示 / 按钮 / 促销文案不是商户（真机 merchant=账单已存在 / 仍记该笔 / 秒杀）
        if (UiChromeText.isUiChrome(value)) return false
        // 纯英文：至少 4 个字符，且不能全是 2~3 字母的渠道/设备标记
        val hasCjk = value.any { it.code in 0x4E00..0x9FFF }
        if (!hasCjk) {
            val letters = value.count { it.isLetter() }
            if (letters < 4) return false
        }
        return true
    }

    fun isAmountLine(text: String): Boolean {
        val value = text.trim()
        if (AMOUNT_LINE.matches(value)) return true
        if (AMOUNT_GARBLED.matches(value)) return true
        return (value.contains("¥") || value.contains("￥")) && AMOUNT_NUMBER.find(value) != null
    }

    private fun isStatusLine(text: String): Boolean = STATUS_WORDS.any { text.contains(it) }

    private fun isTimeLine(text: String): Boolean = DATE_LINE.containsMatchIn(text)

    /** 是否是商户类标签（可带值），用于 P1 向下取值。 */
    private fun isMerchantLabelLine(text: String): Boolean {
        val value = text.trim()
        return MERCHANT_LABEL_WORDS.any { word ->
            value == word || value.startsWith("$word ") || value.startsWith("$word:") ||
                value.startsWith("$word：")
        }
    }

    private fun isLabelLine(text: String): Boolean {
        val value = text.trim().trim(':')
        if (LABEL_EXACT.any { value == it || value.startsWith(it) }) return true
        return LABEL_WITH_VALUE.matches(text)
    }

    private fun isNoiseLine(text: String): Boolean {
        val value = text.trim()
        if (UI_WORDS.any { value == it }) return true
        // v1.3.27：装饰行在「金额上溯」窗口里也只是干扰，直接当噪声跳过
        if (PageChromeFilter.isChrome(value)) return true
        if (NOISE_KEYWORDS.any { value.contains(it) }) return true
        // 单号 / 卡号 / 长数字
        return LONG_DIGITS.containsMatchIn(value)
    }

    // ---------- 配置（便于后续调整） ----------

    private const val CENTER_BAND_RATIO = 0.15
    private const val LOOK_UP_LINES = 4
    private const val LOOK_DOWN_LINES = 2
    private const val LABEL_LOOK_DOWN = 3
    private const val MAX_NAME_LENGTH = 40

    /** 受微信账单适配模块约束：通道 / 收单机构黑名单，任何优先级下都排除。 */
    private val CHANNEL_BLACKLIST = listOf(
        "财付通", "网联", "银联", "微信支付", "支付宝", "快钱", "易宝", "拉卡拉",
        "通联", "汇付天下", "银行", "支付服务", "安全支付", "支付机构", "收单机构",
        // v1.3.28：「钱从哪来」也是通道，不是商户。
        // 账单详情页常把「支付方式：零钱」拆成两行，金额下方直接跟「零钱」，
        // 旧黑名单里只有「银行」系，于是商户被记成「零钱」。花呗 / 余额宝同理。
        "零钱", "零钱通", "余额", "余额宝", "花呗", "数字人民币", "云闪付"
    )

    private val STATUS_WORDS = listOf(
        "支付成功", "付款成功", "扣款成功", "交易成功", "交易完成", "已支付", "支付完成",
        "已付款", "待支付", "未支付", "待付款", "支付中", "处理中", "已退款", "退款成功",
        "已转账", "已领取", "已过期", "转账成功", "已收钱", "收款成功"
    )

    private val UI_WORDS = setOf(
        "返回", "完成", "取消", "确认", "更多", "详情", "查看", "支付", "付款", "收款",
        "交易", "成功", "失败", "全屏", "客服", "订单", "账单", "全部账单", "当前状态"
    )

    private val LABEL_FRAGMENTS = setOf(
        "全称", "简称", "名称", "商户全称", "商户简称", "商户名称", "单号"
    )

    /** 商户类标签词（P1 专用）。 */
    private val MERCHANT_LABEL_WORDS = listOf(
        "商户全称", "商户名称", "商户简称", "商户", "商家", "店铺名称",
        "收款方", "收款人", "交易对方", "付款给", "付款至",
        "Merchant", "Merchant Name", "Payee", "Beneficiary", "Store"
    )

    private val LABEL_EXACT = listOf(
        "商户全称", "商户名称", "商户简称", "商户", "商家", "店铺名称", "收款方", "收款人",
        "交易对方", "付款给", "付款至", "支付方式", "付款方式", "交易单号", "商户单号",
        "订单号", "订单编号", "支付时间", "交易时间", "当前状态", "商品", "商品说明",
        "商品名称", "收单机构", "账单服务", "转账说明"
    )

    private val NOISE_KEYWORDS = listOf(
        "单号", "编号", "流水", "卡号", "尾号", "订单", "时间", "状态", "备注", "说明",
        "优惠", "红包", "积分", "客服", "账单", "明细", "记录", "对订单有疑惑"
    )

    /**
     * 商户类标签 + 值（同行）。支付方式 / 收单机构不在此列——它们不是商户来源。
     *
     * 标签后必须跟「冒号」或「至少一个空白」：否则 `商户全称` 独占一行时，
     * 引擎会回溯成「商户」并把「全称」当成值（v1.3.10 踩过，这里必须防住）。
     */
    private val LABEL_WITH_VALUE = SafeRegex.of(
        """^(?:(?:商户全称|商户名称|商户简称|商户|商家|店铺名称|收款方|收款人|交易对方|付款给|付款至)|(?i:Merchant(?: Name)?|Payee|Beneficiary|Store))(?:\s*[:：]\s*|\s+)(.+)$"""
    )

    /** 支付方式 / 付款方式 + 值，只用于 payment_channel。 */
    private val CHANNEL_WITH_VALUE = SafeRegex.of("""^(?:支付方式|付款方式)\s*[:：]?\s*(.+)$""")

    private val PAYMENT_CHANNEL_LABEL = SafeRegex.of("""(?:支付方式|付款方式)""")

    private val AMOUNT_LINE = SafeRegex.of("^[-+−]?(?:¥|￥)?[0-9][0-9,]*(?:\\.[0-9]{1,2})?元?$")
    private val AMOUNT_GARBLED = SafeRegex.of("^[一—−－-]?[0-9][0-9,]*(?:\\.[0-9]{1,2})?元?$")
    private val AMOUNT_NUMBER = SafeRegex.of("[0-9][0-9,]*(?:\\.[0-9]{1,2})?")
    private val DATE_LINE = SafeRegex.of("20\\d{2}[-/年]\\d{1,2}[-/月]\\d{1,2}")
    private val LONG_DIGITS = SafeRegex.of("\\d{7,}")
}
