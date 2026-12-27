package com.azu.bookkeeper.automation.ocr

import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.core.SafeRegex
import javax.inject.Inject
import javax.inject.Singleton

/** 从 OCR / 读屏 / 通知 / 短信文本中抽取金额、商家、时间、账户线索。 */
@Singleton
class FieldExtractor @Inject constructor() {

    // 注意：全部走 SafeRegex + 字符类里不用 \s。
    // 「[^\s，。；;：:]」这种混排在 Android 17 的 ICU 上会抛 Incorrect Unicode property，
    // 而本类是 @Singleton，构造失败会让注入它的识屏组件直接崩（真实事故）。
    private val amountWithSymbol = SafeRegex.of("(?:¥|￥|RMB|人民币)\\s*([0-9][0-9,]*(?:\\.\\d{1,2})?)")
    private val amountWithYuan = SafeRegex.of("([0-9][0-9,]*(?:\\.\\d{1,2})?)\\s*元")
    private val amountLabelled = SafeRegex.of("(?:金额|订单金额|付款金额|交易金额|扣款金额)\\s*[:：]?\\s*([0-9][0-9,]*(?:\\.\\d{1,2})?)")
    private val amountFinal = SafeRegex.of("(?:实付金额?|实付款|应付金额|合计|支付金额)\\s*[:：]?\\s*([0-9][0-9,]*(?:\\.\\d{1,2})?)")
    private val merchantRegex = SafeRegex.of("""(?:商户名称|商户|收款方|交易对方|付款给|向)\s*[:：]?\s*([^ ，。；;：:\n]{2,20})""")
    private val accountRegex = SafeRegex.of("""(?:银行卡|储蓄卡|信用卡|微信零钱|支付宝余额|付款方式)\s*[:：]?\s*([^ ，。；;：:\n]{2,16})""")

    fun extract(text: String, fallbackTime: Long? = null): ExtractedFields {
        val normalized = OcrTextNormalizer.normalize(text)
        val amountFen = if (PaidAmount.unsafe(normalized)) null else PaidAmount.resolved(normalized)
            ?: extractAmount(PaidAmount.candidateLines(OcrTextNormalizer.normalizeLines(text)).joinToString("\n"))
        val merchant = merchantRegex.find(text)?.groupValues?.get(1)?.trim().orEmpty()
        val billTime = extractTime(text) ?: fallbackTime
        val accountHint = accountRegex.find(text)?.groupValues?.get(1)?.trim().orEmpty()
        return ExtractedFields(amountFen, merchant, billTime, accountHint)
    }

    /**
     * v1.3.19：金额抽取必须做合理性校验。
     *
     * 真机事故：微信收款页被记成 **111845.00 元**（实际 21.60）。原因就是这里「第一个匹配直接返回」，
     * 没有任何长度/上下文判断 —— 页面上任何带 ¥ 的累计额、流水号都能被当成金额。
     */
    private fun extractAmount(text: String): Long? {
        val candidates = sequenceOf(
            amountFinal.findAll(text),
            amountWithSymbol.findAll(text),
            amountLabelled.findAll(text),
            amountWithYuan.findAll(text)
        ).flatMap { matches -> matches.map { it.groupValues[1] } }
        for (raw in candidates) {
            val fen = Money.parse(raw) ?: continue
            if (fen <= 0L) continue
            if (!isPlausibleAmount(raw, fen, text)) continue
            return fen
        }
        return null
    }

    private fun isPlausibleAmount(raw: String, fen: Long, text: String): Boolean {
        val cleaned = raw.replace(",", "")
        val dot = cleaned.indexOf('.')
        val intDigits = if (dot >= 0) dot else cleaned.length
        // 7 位以上整数：流水号 / 订单号 / 卡号
        if (intDigits >= 7) return false
        // 单笔 ≥ ¥100,000：几乎都是累计收款、额度、可用余额
        if (fen >= MAX_SINGLE_BILL_FEN) return false
        val line = text.lineSequence().firstOrNull { it.contains(raw) }.orEmpty()
        if (SERIAL_HINTS.any { line.contains(it) }) return false
        // v1.3.28：「实付 共2件」里的 2 是数量，不是价格。
        // 只挡「无小数、无货币符号、无元字」的孤立短整数，真金额不受影响。
        if (!raw.contains('.') && cleaned.length <= 2 &&
            QUANTITY_HINTS.any { line.contains(it) } &&
            !line.contains("¥") && !line.contains("￥") && !line.contains("元")
        ) return false
        return true
    }

    /**
     * 逐行尝试多格式解析，避免把金额数字误当日期（QA F-10）。
     * 通知 / 读屏常见「交易时间：2026-11-22 12:30:45」带标签前缀，
     * 整行直接 parseFlexible 必然失败 → 先抽出日期时间子串再解析，保留秒。
     */
    private fun extractTime(text: String): Long? {
        // v1.7.9：优先统一走交易时间解析（排除门票有效期/使用日期/入住离店日期等非交易时间）。
        com.azu.bookkeeper.automation.capture.ReceiptTimeResolver.transactionTimeMillis(text)
            ?.let { return it }
        val skipWords = listOf("有效期", "使用日期", "入园", "入住", "离店", "出行日期", "预约", "星期")
        return text.lines()
            .map { it.trim() }
            .filterNot { line -> skipWords.any { it in line } }
            .firstNotNullOfOrNull { line ->
                val token = DATE_TIME_TOKEN.find(line)?.value?.trim()
                    ?: line.takeIf { it.length >= 8 && it.any { c -> c == '-' || c == '/' || c == '年' } }
                token?.let { DateTimeUtils.parseFlexible(it) }
            }
    }

    private companion object {
        /** 单笔上限（分）：¥100,000。超过这个数只可能是累计/额度，不是一笔账。 */
        const val MAX_SINGLE_BILL_FEN = 10_000_000L

        /** 出现在这些词所在行时，数字几乎不可能是金额。 */
        val SERIAL_HINTS = listOf(
            "单号", "编号", "流水", "卡号", "尾号", "手机号", "累计", "余额", "额度",
            "验证码", "总数", "笔数",
            // v1.3.20：这些是金额构成项，不是最终实付
            "小计", "原价", "优惠", "运费", "商品总价"
        )

        /** v1.3.28：数量语境，配合「孤立短整数」判断，避免把件数当金额。 */
        val QUANTITY_HINTS = listOf("件", "个", "数量", "×", "x", "笔", "条", "人", "份", "箱", "套", "共")

        /** 从带标签的行中抓取 ISO/中文日期时间子串（含可选秒）。 */
        val DATE_TIME_TOKEN = SafeRegex.of(
            """20\d{2}[-/年]\d{1,2}[-/月]\d{1,2}日?(?:[ \t\u00a0\u3000]+\d{1,2}:\d{2}(?::\d{2})?)?"""
        )
    }
}
