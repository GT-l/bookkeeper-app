package com.azu.bookkeeper.domain.usecase.importflow

import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.domain.model.*
import com.azu.bookkeeper.domain.repository.AccountRepository
import com.azu.bookkeeper.domain.repository.BillRepository
import com.azu.bookkeeper.domain.repository.CategoryRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

internal class ImportFixture {
    val bills = mockk<BillRepository>()
    private val categories = mockk<CategoryRepository>()
    private val accounts = mockk<AccountRepository>()
    private val fields = listOf(ImportField.BILL_TIME, ImportField.AMOUNT, ImportField.BILL_TYPE,
        ImportField.REMARK, ImportField.ACCOUNT_TO)
    private val header = fields.map { it.key }
    private val mapping = FieldMapping(header.associateWith { it })

    init {
        every { categories.observeByBook(1L, any()) } returns flowOf(emptyList())
        every { accounts.observeAll(1L) } returns flowOf(emptyList())
        coEvery { bills.findDuplicate(any()) } returns Result.Success(null)
    }

    suspend fun preview(vararg rows: List<String>, dedup: Boolean = true): ImportPreviewResult {
        val options = PreviewOptions(bookId = 1L, defaultAccountId = 7L,
            defaultCategoryId = 2L, recognizeTransfer = true, signRule = true, dedupEnabled = dedup)
        return checkNotNull(PreviewImportUseCase(categories, accounts, bills)(
            rows.toList(), header, mapping, options
        ).getOrNull())
    }
}

class ImportPreviewRegressionTest {
    private val fixture = ImportFixture()

    @Test fun mixedRowsPreserveCentsAndExcludeTransfersAndFailures() = runTest {
        val result = fixture.preview(
            listOf("1700000000", "-1.25"),
            listOf("1700000001", "￥1,000.05"),
            listOf("1700000002", "32", "转账", "", "储蓄卡"),
            listOf("1700000003", "0"),
            listOf("非法日期", "100"),
            listOf("1700000005", "金额未知")
        )
        assertEquals(3, result.summary.validRows)
        assertEquals(3, result.summary.failedRows)
        assertEquals(99880L, result.summary.balanceDeltaFen)
        assertEquals(BillType.TRANSFER, result.rows[2].billType)
        assertEquals("储蓄卡", result.rows[2].accountToName)
        assertEquals(listOf(4, 5, 6), result.rows.filter { it.isFailed }.map { it.lineNo })
    }

    @Test fun secondAndMillisecondTimestampsShareKeyAfterWhitespaceCleanup() = runTest {
        val result = fixture.preview(
            listOf("1700000000", "8", "支出", " 午餐  饮料 "),
            listOf("1700000000999", "8.00", "支出", "午餐 饮料"),
            listOf("1700000001000", "8", "支出", "午餐 饮料")
        )
        assertEquals(listOf(false, true, false), result.rows.map { it.duplicate })
        assertEquals(-1600L, result.summary.balanceDeltaFen)
    }

    @Test fun existingBillExcludedOnlyWhenLookupEnabled() = runTest {
        val row = listOf("1700000000", "18", "支出")
        coEvery { fixture.bills.findDuplicate(any()) } returns Result.Success(
            Bill(bookId = 1L, amountFen = 1800L, billTime = 1700000000000L, accountFrom = 7L)
        )
        assertEquals(1, fixture.preview(row).summary.duplicateRows)
        assertEquals(1, fixture.preview(row, dedup = false).summary.validRows)
    }

    @Test fun differentRemarksAndAmountsRemainDistinct() = runTest {
        val result = fixture.preview(
            listOf("1700000000", "5", "支出", "停车"),
            listOf("1700000000", "5", "支出", "早餐"),
            listOf("1700000000", "5.01", "支出", "停车")
        )
        assertEquals(3, result.summary.validRows)
        assertEquals(-1501L, result.summary.balanceDeltaFen)
    }
}
