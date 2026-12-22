package com.azu.bookkeeper.domain.usecase.importflow

import com.azu.bookkeeper.automation.classify.CategoryKeywordGuesser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 期望行为。修复对应问题后移入 app/src/test。 */
class BookReviewAcceptanceTest {
    @Test fun disablingDedupKeepsIdenticalRowsWithinFile() = runTest {
        val row = listOf("1700000000", "8", "支出", "停车")
        val result = ImportFixture().preview(row, row, dedup = false)
        assertEquals(2, result.summary.validRows)
        assertEquals(-1600L, result.summary.balanceDeltaFen)
    }

    @Test fun equalIncomeAndExpenseAreNotDuplicates() = runTest {
        val result = ImportFixture().preview(
            listOf("1700000000", "8", "支出", "差旅"),
            listOf("1700000000", "8", "收入", "差旅")
        )
        assertEquals(2, result.summary.validRows)
        assertEquals(0L, result.summary.balanceDeltaFen)
    }

    @Test fun differentTransferDestinationsRemainDistinct() = runTest {
        val result = ImportFixture().preview(
            listOf("1700000000", "8", "转账", "", "储蓄卡"),
            listOf("1700000000", "8", "转账", "", "现金")
        )
        assertEquals(2, result.summary.validRows)
    }

    @Test fun transferWithoutDestinationRequiresCorrection() = runTest {
        val row = ImportFixture().preview(listOf("1700000000", "8", "转账")).rows.single()
        assertFalse(row.isImportable)
    }

    @Test fun pageChromeDoesNotOverrideTaxiMerchant() {
        assertEquals("交通", CategoryKeywordGuesser.guess("滴滴出行\n返回首页\n查看订单页面")?.categoryKeyword)
    }

    @Test fun pharmacyIsMedicalDespiteGenericStoreSuffix() {
        assertEquals("医疗", CategoryKeywordGuesser.guess("平安药店")?.categoryKeyword)
    }
}
