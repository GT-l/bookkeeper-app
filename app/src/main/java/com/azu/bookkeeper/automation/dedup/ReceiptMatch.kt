package com.azu.bookkeeper.automation.dedup

import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillSource
import com.azu.bookkeeper.domain.model.CaptureType
import kotlin.math.abs

/** 同一订单可同时出现在购物、支付、通知和银行短信中。金额相同只构成待核对线索。 */
object ReceiptMatch {
    enum class Decision { NEW, REVIEW, SAME }
    const val WINDOW_MS = 90_000L
    const val DUPLICATE = "E_CAPTURE_DUPLICATE"
    const val UNCERTAIN = "E_CAPTURE_REVIEW"

    private val reference = Regex(
        """(商户订单号|商户单号|订单编号|订单号|交易单号|交易号|交易编号|交易订单号|转账单号|支付单号|支付订单号|交易流水号)[ :：\n\r\t\u00a0]*(?:复制[ :：\n\r\t]*)?([A-Za-z0-9_-]{8,64})(?![A-Za-z0-9_-])"""
    )

    private fun references(text: String) = reference.findAll(text).mapNotNull { match ->
        val value = match.groupValues[2]
        if (value.count { it.isDigit() } < 6) return@mapNotNull null
        val type = when (match.groupValues[1]) {
            "订单号", "订单编号", "商户单号", "商户订单号" -> "order"
            else -> "payment"
        }
        type to value
    }.take(6).toList()

    fun ids(text: String) = references(text).map { it.second }.distinct()

    /** 支付宝订单号常在长页面末尾，截断正文时保留独立的完整凭据，避免只存到半个单号。 */
    fun boundedText(text: String, limit: Int = 2000): String {
        if (text.length <= limit) return text
        val matches = reference.findAll(text).filter { it.groupValues[2].count(Char::isDigit) >= 6 }.take(6).toList()
        val suffix = matches.joinToString("") { "\n" + it.groupValues[1] + " " + it.groupValues[2] }
        if (suffix.length >= limit) return text.take(limit)
        val end = limit - suffix.length
        val cut = matches.firstOrNull { end in it.range }?.range?.first ?: end
        return text.take(cut) + suffix
    }

    fun isWalletScreen(bill: Bill): Boolean =
        bill.source == BillSource.AUTO_CAPTURE &&
            (bill.captureType == CaptureType.ACCESSIBILITY_TEXT || bill.captureType == CaptureType.PROJECTION_IMAGE) &&
            (bill.sourcePackage == PaymentScreenRecognizer.ALIPAY || bill.sourcePackage == PaymentScreenRecognizer.WECHAT)

    private val preciseTime = Regex("""[0-9]{1,2}:[0-9]{2}:[0-9]{2}""")
    fun decide(old: Bill, next: Bill, window: Long = WINDOW_MS): Decision {
        if (old.bookId != next.bookId || old.amountFen != next.amountFen ||
            old.billType != next.billType || old.source == BillSource.ADJUSTMENT) return Decision.NEW
        val a = references(old.ocrRawText)
        val b = references(next.ocrRawText)
        if (a.any { left -> b.any { it.second == left.second } }) return Decision.SAME
        val sameApp = old.sourcePackage.isNotBlank() && old.sourcePackage == next.sourcePackage
        if (sameApp && a.any { left -> b.any { it.first == left.first } }) return Decision.NEW

        val elapsed = abs(old.billTime - next.billTime)
        val writtenApart = abs(old.createAt - next.createAt)
        val screens = sameApp && isWalletScreen(old) && isWalletScreen(next)
        // 先展示金额后加载历史交易时间的详情，两次识别时间可能相差数日。
        val progressive = screens && writtenApart <= window &&
            (PaymentScreenRecognizer.transactionTimeKey(old.ocrRawText).isBlank() !=
                PaymentScreenRecognizer.transactionTimeKey(next.ocrRawText).isBlank())
        if (elapsed > window && !progressive) return Decision.NEW
        val sameChannel = sameApp && old.captureType == next.captureType
        val sms = old.captureType == CaptureType.SMS || next.captureType == CaptureType.SMS
        val merchant = old.remark.substringBefore(" · ").trim()
        val sameMerchant = DuplicateRules.isValidMerchant(merchant) &&
            merchant == next.remark.substringBefore(" · ").trim() && !merchant.startsWith("银行扣款-")
        if (old.source != BillSource.AUTO_CAPTURE) {
            return if (sameMerchant && elapsed <= 5000L) Decision.REVIEW else Decision.NEW
        }
        if (screens && old.ocrRawText.isNotBlank() && next.ocrRawText.isNotBlank()) {
            if (old.ocrRawText == next.ocrRawText && "详情" in old.ocrRawText) return Decision.SAME
            if (progressive) {
                val part = listOf(old.ocrRawText, next.ocrRawText).minBy { it.length }.trim()
                val full = listOf(old.ocrRawText, next.ocrRawText).maxBy { it.length }
                return if (part.length >= 10 && full.contains(part) && "详情" in part && writtenApart < 15_000L)
                    Decision.SAME else Decision.REVIEW
            }
        }
        if (sameChannel && old.ocrRawText.isNotBlank() && old.ocrRawText == next.ocrRawText &&
            elapsed <= 5000L) return Decision.SAME
        val oldTime = PaymentScreenRecognizer.transactionTimeKey(old.ocrRawText)
        val newTime = PaymentScreenRecognizer.transactionTimeKey(next.ocrRawText)
        if (sameApp && oldTime.isNotBlank() && newTime.isNotBlank() && oldTime != newTime)
            return Decision.NEW
        // 同一笔单据的局部帧与完整帧常缺少一侧的商户名，秒级交易时间仍可核对。
        if (sameApp && oldTime == newTime && preciseTime.containsMatchIn(oldTime) &&
            (sameMerchant || merchant.isBlank() || next.remark.isBlank() ||
                old.ocrRawText == next.ocrRawText)) return Decision.SAME
        if (sameMerchant && elapsed <= 5000L && (!sameChannel || oldTime.isNotBlank() && oldTime == newTime))
            return Decision.SAME
        if (sameChannel && !sameMerchant && elapsed > 5000L &&
            old.ocrRawText != next.ocrRawText && DuplicateRules.isValidMerchant(merchant) &&
            DuplicateRules.isValidMerchant(next.remark.substringBefore(" · ").trim()) &&
            (a.isEmpty() == b.isEmpty())) return Decision.NEW
        if (sameChannel && old.accountFrom != next.accountFrom && !sms) return Decision.NEW
        return Decision.REVIEW
    }
}
