package com.azu.bookkeeper.domain.usecase.importflow

import com.azu.bookkeeper.core.Constants
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.domain.model.*
import com.azu.bookkeeper.domain.repository.*
import com.azu.bookkeeper.domain.usecase.bill.BulkInsertBillsUseCase
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

internal class CommitFixture {
    val bills = mockk<BillRepository>()
    val categories = mockk<CategoryRepository>()
    val batches = mutableListOf<List<Bill>>()
    private val tasks = mockk<ImportRepository>()
    private val commit = CommitImportUseCase(categories, mockk(), BulkInsertBillsUseCase(bills), tasks)

    init {
        coEvery { tasks.createTask(any(), any(), any()) } returns Result.Success(1L)
        coEvery { tasks.updateTask(any()) } returns Result.Success(Unit)
        coEvery { tasks.writeReport(any(), any(), any()) } returns Result.Success("report.csv")
        coEvery { categories.ensureDefaults(1L) } returns Result.Success(Unit)
        coEvery { bills.findDuplicate(any()) } returns Result.Success(null)
        coEvery { bills.bulkInsert(any()) } answers {
            val batch = firstArg<List<Bill>>()
            batches.add(batch)
            Result.Success(batch.size)
        }
    }

    fun row(number: Int) = ImportRow(lineNo = number, billTime = 1700000000000L + number * 1000L,
        amountFen = 800L, categoryId = 2L, accountFromId = 7L)

    suspend fun submit(rows: List<ImportRow>, dedup: Boolean = true): ImportReport {
        val input = CommitImportInput(rows, options = PreviewOptions(bookId = 1L, dedupEnabled = dedup),
            dedupEnabled = dedup)
        return checkNotNull(commit(input).getOrNull())
    }
}

class ImportCommitRegressionTest {
    private val fixture = CommitFixture()

    @Test fun batchBoundaryPreservesEveryRowInOrder() = runTest {
        val size = Constants.IMPORT_BATCH_SIZE
        val rows = (1..size + 1).map(fixture::row)
        val report = fixture.submit(rows, dedup = false)
        assertEquals(listOf(size, 1), fixture.batches.map { it.size })
        assertEquals(rows.map { it.billTime }, fixture.batches.flatten().map { it.billTime })
        assertEquals(rows.size, report.successRows)
    }

    @Test fun excludedRowsNeverReachPersistence() = runTest {
        val report = fixture.submit(listOf(fixture.row(1), fixture.row(2).copy(skipped = true),
            fixture.row(3).copy(duplicate = true)))
        assertEquals(1, report.successRows)
        assertEquals(1, report.skippedRows)
        assertEquals(1, report.duplicateRows)
        assertEquals(fixture.row(1).billTime, fixture.batches.single().single().billTime)
    }
}
