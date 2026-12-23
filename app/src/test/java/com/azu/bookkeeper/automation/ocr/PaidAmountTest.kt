package com.azu.bookkeeper.automation.ocr

import com.azu.bookkeeper.automation.dedup.MoneyKey
import org.junit.Assert.*
import org.junit.Test

class PaidAmountTest {
    @Test fun netAmountBeatsTotalOnBothPaths() {
        for (paid in listOf("实付\n¥18.20", "实际支付：18.20元", "实付金额\n￥\n18.20")) {
            val page = "订单详情\n订单金额 ¥33.00\n优惠 ¥14.80\n$paid\n已送达"
            assertEquals(1820L, PaymentTextAnalyzer().analyze(page).amountFen)
            assertEquals(1820L, MoneyKey.fenOf(page))
        }
    }

    @Test fun doNotTreatCountsOrOrderIdsAsPaid() {
        assertNull(PaidAmount.fen("实付 共2件 ¥12.00"))
        assertNull(PaidAmount.fen("实付 2件"))
        assertNull(PaidAmount.fen("实付\n订单号 1234567890123456"))
        assertNull(PaidAmount.fen("实付 18.20\n实付 21.30"))
    }
}
