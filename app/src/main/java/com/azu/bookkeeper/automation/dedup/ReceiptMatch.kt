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
        """(商户订单号|商户单号|订单编号|订单号|交易单号|交易号|转账单号|支付单号|交易流水号)[ :：\n\t]*([A-Za-z0-9_-]{8,64})(?![A-Za-z0-9_-])"""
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

    fun decide(old: Bill, next: Bill, window: Long = WINDOW_MS): Decision {
        if (old.bookId != next.bookId || old.amountFen != next.amountFen ||
            old.billType != next.billType || old.source == BillSource.ADJUSTMENT) return Decision.NEW
        val a = references(old.ocrRawText)
        val b = references(next.ocrRawText)
        if (a.any { left -> b.any { it.second == left.second } }) return Decision.SAME
        val sameApp = old.sourcePackage.isNotBlank() && old.sourcePackage == next.sourcePackage
        if (sameApp && a.any { left -> b.any { it.first == left.first } }) return Decision.NEW

        val elapsed = abs(old.billTime - next.billTime)
        if (elapsed > window) return Decision.NEW
        val sameChannel = sameApp && old.captureType == next.captureType
        val sms = old.captureType == CaptureType.SMS || next.captureType == CaptureType.SMS
        val merchant = old.remark.substringBefore(" · ").trim()
        val sameMerchant = DuplicateRules.isValidMerchant(merchant) &&
            merchant == next.remark.substringBefore(" · ").trim() && !merchant.startsWith("银行扣款-")
        if (old.source != BillSource.AUTO_CAPTURE) {
            return if (sameMerchant && elapsed <= 5000L) Decision.REVIEW else Decision.NEW
        }
        if (sameChannel && old.ocrRawText.isNotBlank() && old.ocrRawText == next.ocrRawText &&
            elapsed <= 5000L) return Decision.SAME
        val oldTime = PaymentScreenRecognizer.transactionTimeKey(old.ocrRawText)
        val newTime = PaymentScreenRecognizer.transactionTimeKey(next.ocrRawText)
        if (sameApp && oldTime.isNotBlank() && newTime.isNotBlank() && oldTime != newTime)
            return Decision.NEW
        if (sameMerchant && elapsed <= 5000L && (!sameChannel || oldTime.isNotBlank() && oldTime == newTime))
            return Decision.SAME
        if (sameChannel && !sameMerchant && elapsed > 5000L) return Decision.NEW
        if (sameChannel && old.accountFrom != next.accountFrom && !sms) return Decision.NEW
        return Decision.REVIEW
    }
}
