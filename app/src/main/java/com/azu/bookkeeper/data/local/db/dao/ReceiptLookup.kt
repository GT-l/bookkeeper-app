package com.azu.bookkeeper.data.local.db.dao

import com.azu.bookkeeper.automation.dedup.ReceiptMatch
import com.azu.bookkeeper.data.mapper.toDomain
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.CaptureType

/** 时间范围使用账本索引。携带订单号时也查历史记录，避免隔天回看重复扣账。 */
suspend fun BillDao.receiptDecision(bill: Bill, smsWindow: Long = ReceiptMatch.WINDOW_MS): ReceiptMatch.Decision {
    // 短信可能先于读屏到达，不能由最后到达的通道单方面决定窗口。
    val window = maxOf(ReceiptMatch.WINDOW_MS, smsWindow)
    val rows = findByTimeRange(bill.bookId, bill.billTime - window, bill.billTime + window)
        .filter { it.amountFen == bill.amountFen && it.billType == bill.billType.code }
        .map { it.toDomain() }
    val visible = if (ReceiptMatch.isWalletScreen(bill)) {
        recentScreenReceipts(bill.bookId, bill.amountFen, bill.billType.code, bill.sourcePackage,
            bill.createAt - ReceiptMatch.WINDOW_MS, bill.createAt + ReceiptMatch.WINDOW_MS).map { it.toDomain() }
    } else emptyList()
    val recent = (rows + visible).maxOfOrNull { old ->
        val sms = old.captureType == CaptureType.SMS || bill.captureType == CaptureType.SMS
        ReceiptMatch.decide(old, bill, if (sms) smsWindow else ReceiptMatch.WINDOW_MS)
    } ?: ReceiptMatch.Decision.NEW
    if (recent == ReceiptMatch.Decision.SAME) return recent
    for (id in ReceiptMatch.ids(bill.ocrRawText)) {
        val history = byReceiptReference(bill.bookId, bill.amountFen, bill.billType.code, id)
        if (history.any { ReceiptMatch.decide(it.toDomain(), bill) == ReceiptMatch.Decision.SAME })
            return ReceiptMatch.Decision.SAME
    }
    return recent
}
