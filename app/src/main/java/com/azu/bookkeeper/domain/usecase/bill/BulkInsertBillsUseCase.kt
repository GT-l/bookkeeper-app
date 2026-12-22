package com.azu.bookkeeper.domain.usecase.bill

import com.azu.bookkeeper.core.AppError
import com.azu.bookkeeper.core.Constants
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.chunkedBySize
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.repository.BillRepository
import javax.inject.Inject

/**
 * 批量写入结果（R07）：按批顺序提交，后面的批次失败时前面的批次已经落库，
 * [uncommittedStartIndex] 是候选中第一条未提交账单的下标（-1 表示全部提交成功）。
 */
data class BulkInsertOutcome(
    val inserted: Int,
    val uncommittedStartIndex: Int = -1,
    val error: AppError? = null
) {
    val allCommitted: Boolean get() = error == null
}

/** 批量导入：每 500 条一批并回调进度；任一批失败立即停止并如实返回已提交范围。 */
class BulkInsertBillsUseCase @Inject constructor(
    private val repository: BillRepository
) {

    suspend operator fun invoke(
        bills: List<Bill>,
        skipDuplicates: Boolean = true,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): BulkInsertOutcome {
        val candidates = if (skipDuplicates) {
            bills.filter { bill ->
                when (val existing = repository.findDuplicate(bill.dedupKey())) {
                    is Result.Success -> existing.data == null
                    is Result.Error -> true // 查询失败不阻塞导入，由后续写入事务保证原子性
                    Result.Loading -> true
                }
            }
        } else {
            bills
        }

        var inserted = 0
        var processed = 0
        candidates.chunkedBySize(Constants.IMPORT_BATCH_SIZE).forEach { batch ->
            when (val result = repository.bulkInsert(batch)) {
                is Result.Success -> {
                    inserted += result.data
                    processed += batch.size
                    onProgress(inserted, candidates.size)
                }
                is Result.Error -> {
                    onProgress(inserted, candidates.size)
                    return BulkInsertOutcome(inserted, processed, result.error)
                }
                Result.Loading -> Unit
            }
        }
        onProgress(inserted, candidates.size)
        return BulkInsertOutcome(inserted, -1, null)
    }
}
