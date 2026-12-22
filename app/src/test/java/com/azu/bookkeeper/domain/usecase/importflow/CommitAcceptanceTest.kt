package com.azu.bookkeeper.domain.usecase.importflow

import com.azu.bookkeeper.core.AppError
import com.azu.bookkeeper.core.Constants
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.domain.model.BillType
import io.mockk.coEvery
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CommitAcceptanceTest {
    private val fixture = CommitFixture()

    @Test fun partialFailureReportsRowsAlreadyCommitted() = runTest {
        val size = Constants.IMPORT_BATCH_SIZE
        coEvery { fixture.bills.bulkInsert(match { it.size == 1 }) } returns Result.Error(AppError.Import())
        val report = fixture.submit((1..size + 1).map(fixture::row), dedup = false)
        assertEquals(size, fixture.batches.flatten().size)
        assertEquals(size, report.successRows)
        assertEquals(1, report.failedRows)
    }

    @Test fun missingAccountIsReportedInsteadOfSilentlyDropped() = runTest {
        val report = fixture.submit(listOf(fixture.row(1).copy(accountFromId = 0L)))
        assertEquals(1, report.failedRows)
    }

    @Test fun sameCategoryNameInDifferentDirectionsUsesSeparateIds() = runTest {
        coEvery { fixture.categories.insert(any()) } returnsMany listOf(Result.Success(11L), Result.Success(12L))
        val expense = fixture.row(1).copy(categoryId = 0L, categoryName = "差旅", createCategory = true)
        val income = expense.copy(lineNo = 2, billTime = expense.billTime + 1000, billType = BillType.INCOME)
        fixture.submit(listOf(expense, income))
        assertEquals(listOf(11L, 12L), fixture.batches.flatten().map { it.categoryId })
    }

    @Test fun forcedKeepDuplicateIsCommittedOnceAndPlainDuplicateSkipped() = runTest {
        val kept = fixture.row(1).copy(duplicate = true, forcedKeep = true)
        val dropped = fixture.row(2).copy(duplicate = true)
        val report = fixture.submit(listOf(kept, dropped))
        assertEquals(1, report.successRows)
        assertEquals(1, report.duplicateRows)
        assertEquals(listOf(kept.billTime), fixture.batches.flatten().map { it.billTime })
    }
}
