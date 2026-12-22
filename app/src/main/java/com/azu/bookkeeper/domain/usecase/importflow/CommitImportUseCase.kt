package com.azu.bookkeeper.domain.usecase.importflow

import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.core.safeResult
import com.azu.bookkeeper.domain.model.Account
import com.azu.bookkeeper.domain.model.AccountType
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillSource
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.Category
import com.azu.bookkeeper.domain.model.CategoryKind
import com.azu.bookkeeper.domain.model.CycleType
import com.azu.bookkeeper.domain.model.ImportFailure
import com.azu.bookkeeper.domain.model.ImportReport
import com.azu.bookkeeper.domain.model.ImportRow
import com.azu.bookkeeper.domain.model.ImportTask
import com.azu.bookkeeper.domain.model.ImportTaskStatus
import com.azu.bookkeeper.domain.model.PreviewOptions
import com.azu.bookkeeper.domain.repository.AccountRepository
import com.azu.bookkeeper.domain.repository.CategoryRepository
import com.azu.bookkeeper.domain.repository.ImportRepository
import com.azu.bookkeeper.domain.usecase.bill.BillValidation
import com.azu.bookkeeper.domain.usecase.bill.BulkInsertBillsUseCase
import java.util.Locale
import javax.inject.Inject

/** 步骤 5 提交参数。 */
data class CommitImportInput(
    val rows: List<ImportRow>,
    val failures: List<ImportFailure> = emptyList(),
    val options: PreviewOptions = PreviewOptions(),
    val templateId: Long = 0L,
    val sourceUri: String = "",
    val dedupEnabled: Boolean = true
)

/**
 * 步骤 5：后台批量入账 + 进度 + 导入报告。
 *
 * v1.6.3（R05–R07）：
 * - 去重状态由预览页决定（自动重复 / 用户强制保留 / 跳过互斥），强制保留行不会再被提交阶段过滤；
 * - 分类缓存键包含账本 + 方向 + 规范化名称，收入和支出同名分类各自建 ID；
 * - 构造账单后走与手动入口共用的 [BillValidation]（转账缺目标 / 同账户 / 未解析直接记失败）；
 * - 按批提交失败时如实报告已提交成功数，未提交行按原始行号记录并提供原样重试（不会重发已提交行）；
 * - 成功 / 失败 / 重复 / 跳过互斥且总和等于源行数。
 */
class CommitImportUseCase @Inject constructor(
    private val categoryRepository: CategoryRepository,
    private val accountRepository: AccountRepository,
    private val bulkInsertBills: BulkInsertBillsUseCase,
    private val importRepository: ImportRepository
) {

    private data class ResolvedPair(val row: ImportRow, val bill: Bill)

    suspend operator fun invoke(
        input: CommitImportInput,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<ImportReport> = safeResult {
        val totalRows = input.rows.size + input.failures.size
        val taskId = importRepository.createTask(input.sourceUri, input.templateId, totalRows).getOrNull() ?: 0L
        importRepository.updateTask(
            ImportTask(
                taskId = taskId,
                templateId = input.templateId,
                filePath = input.sourceUri,
                status = ImportTaskStatus.RUNNING,
                totalRows = totalRows
            )
        )

        categoryRepository.ensureDefaults(input.options.bookId)
        // 分类缓存键：账本 + 方向 + 规范化名称（R06：同名收支分类 ID 必须独立）
        val createdCategories = LinkedHashMap<String, Long>()
        val createdCategoryNames = mutableListOf<String>()
        val createdAccounts = LinkedHashMap<String, Long>()

        val failures = mutableListOf<ImportFailure>()
        failures += input.failures
        val seenKeys = HashSet<String>()
        val resolved = mutableListOf<ResolvedPair>()

        var skippedCount = 0
        var failedRowCount = input.failures.size
        var duplicateCount = 0

        input.rows.forEach { row ->
            when {
                row.skipped -> {
                    skippedCount++
                    return@forEach
                }
                row.isFailed -> {
                    failedRowCount++
                    failures += ImportFailure(
                        rowIndex = row.lineNo,
                        reason = row.errorMessage.orEmpty(),
                        raw = row.cells.joinToString(" | ")
                    )
                    return@forEach
                }
                row.duplicate && !row.forcedKeep -> {
                    duplicateCount++
                    return@forEach
                }
            }

            val categoryId = resolveCategoryId(row, input.options, createdCategories, createdCategoryNames)
            val accountFromId = resolveAccountId(
                row.accountFromName, row.accountFromId, input.options, createdAccounts, allowDefault = true
            )
            val accountToId = if (row.billType == BillType.TRANSFER) {
                if (row.accountToId <= 0L && row.accountToName.isBlank()) {
                    0L
                } else {
                    resolveAccountId(
                        row.accountToName, row.accountToId, input.options, createdAccounts, allowDefault = false
                    )
                }
            } else {
                0L
            }
            val bill = Bill(
                bookId = input.options.bookId,
                billType = row.billType,
                amountFen = row.amountFen,
                categoryId = categoryId,
                tagIds = emptyList(),
                accountFrom = accountFromId,
                accountTo = accountToId,
                billTime = row.billTime,
                remark = row.remark,
                source = BillSource.IMPORT,
                cycleType = CycleType.NONE,
                createAt = DateTimeUtils.nowMillis(),
                updateAt = DateTimeUtils.nowMillis()
            )
            val validation = BillValidation.validate(bill)
            val resolutionError = when {
                validation != null -> validation.userMessage
                bill.billType != BillType.TRANSFER && categoryId <= 0L -> "无法解析分类"
                bill.accountFrom <= 0L -> "无法解析账户"
                bill.billType == BillType.TRANSFER && bill.accountTo <= 0L -> "无法解析转入账户"
                else -> null
            }
            if (resolutionError != null) {
                failedRowCount++
                failures += ImportFailure(
                    rowIndex = row.lineNo,
                    reason = resolutionError,
                    raw = row.cells.joinToString(" | ")
                )
                return@forEach
            }
            // 批内去重：强制保留行跳过检测；预览阶段产生的重复行已在上方排除。
            if (input.dedupEnabled && !row.forcedKeep) {
                if (!seenKeys.add(bill.dedupKey().asString())) {
                    duplicateCount++
                    return@forEach
                }
            }
            resolved += ResolvedPair(row, bill)
        }

        // 写入：候选均已通过校验，skipDuplicates=false 避免再次把强制保留行过滤掉。
        val outcome = if (resolved.isEmpty()) {
            null
        } else {
            bulkInsertBills(
                bills = resolved.map { it.bill },
                skipDuplicates = false,
                onProgress = onProgress
            )
        }
        val committedCount = when {
            outcome == null -> 0
            outcome.uncommittedStartIndex < 0 -> resolved.size
            else -> outcome.uncommittedStartIndex.coerceIn(0, resolved.size)
        }
        val committed = resolved.subList(0, committedCount)
        val uncommittedRows = mutableListOf<ImportRow>()
        if (outcome != null && outcome.error != null) {
            val reason = "写入失败：${outcome.error.userMessage}"
            for (index in committedCount until resolved.size) {
                val item = resolved[index]
                uncommittedRows += item.row
                failedRowCount++
                failures += ImportFailure(
                    rowIndex = item.row.lineNo,
                    reason = reason,
                    raw = item.row.cells.joinToString(" | ")
                )
            }
        }

        // 报告失败明细：失败行 + 跳过行 + 重复行（互不重叠，按原始行号排序）。
        val reportEntries = buildList {
            addAll(failures)
            input.rows.forEach { row ->
                when {
                    row.skipped -> add(
                        ImportFailure(
                            rowIndex = row.lineNo,
                            reason = "用户在预览页跳过",
                            raw = row.cells.joinToString(" | ")
                        )
                    )
                    !row.isFailed && row.duplicate && !row.forcedKeep -> add(
                        ImportFailure(
                            rowIndex = row.lineNo,
                            reason = "命中重复账单",
                            raw = row.cells.joinToString(" | ")
                        )
                    )
                }
            }
        }.distinctBy { it.rowIndex to it.reason }.sortedBy { it.rowIndex }

        val reportPath = importRepository.writeReport(
            fileName = "import_report_${taskId}_${DateTimeUtils.nowMillis()}.csv",
            header = listOf("行号", "状态", "原始内容", "说明"),
            rows = reportEntries.map {
                listOf(it.rowIndex.toString(), it.reason, it.raw, "请修正源文件后重新导入，或在预览页编辑/跳过")
            }
        ).getOrNull().orEmpty()

        val successRows = committed.size
        val taskStatus = when {
            failedRowCount == 0 -> ImportTaskStatus.SUCCESS
            successRows > 0 -> ImportTaskStatus.PARTIAL
            else -> ImportTaskStatus.FAILED
        }
        importRepository.updateTask(
            ImportTask(
                taskId = taskId,
                templateId = input.templateId,
                filePath = input.sourceUri,
                status = taskStatus,
                totalRows = totalRows,
                successRows = successRows,
                failedRows = failedRowCount,
                reportPath = reportPath
            )
        )
        onProgress(successRows, resolved.size.coerceAtLeast(1))

        val committedBills = committed.map { it.bill }
        ImportReport(
            taskId = taskId,
            totalRows = totalRows,
            successRows = successRows,
            expenseRows = committedBills.count { it.billType == BillType.EXPENSE },
            incomeRows = committedBills.count { it.billType == BillType.INCOME },
            transferRows = committedBills.count { it.billType == BillType.TRANSFER },
            skippedRows = skippedCount,
            failedRows = failedRowCount,
            duplicateRows = duplicateCount,
            createdCategories = createdCategoryNames.distinct(),
            createdAccounts = createdAccounts.keys.toList(),
            reportPath = reportPath,
            failures = failures.sortedBy { it.rowIndex },
            uncommittedRows = uncommittedRows
        ).also { report ->
            // 契约自检：互斥计数总和必须等于源行数（失败/成功/重复/跳过不重不漏）。
            val sum = report.successRows + report.failedRows + report.duplicateRows + report.skippedRows
            check(sum == totalRows) {
                "import report rows mismatch: sum=$sum total=$totalRows"
            }
        }
    }

    private suspend fun resolveCategoryId(
        row: ImportRow,
        options: PreviewOptions,
        created: MutableMap<String, Long>,
        createdNames: MutableList<String>
    ): Long {
        if (row.categoryId > 0L) return row.categoryId
        if (!row.createCategory || row.categoryName.isBlank()) return options.defaultCategoryId
        val name = row.categoryName.trim()
        val kind = if (row.billType == BillType.INCOME) CategoryKind.INCOME else CategoryKind.EXPENSE
        val key = categoryCacheKey(options.bookId, kind, name)
        if (key in created) return created[key] ?: 0L
        val category = Category(
            bookId = options.bookId,
            kind = kind,
            name = name,
            parentId = 0L,
            sortOrder = 0
        )
        val id = categoryRepository.insert(category).getOrNull() ?: return 0L
        if (id <= 0L) return 0L
        created[key] = id
        createdNames += name
        return id
    }

    private suspend fun resolveAccountId(
        name: String,
        existingId: Long,
        options: PreviewOptions,
        created: MutableMap<String, Long>,
        allowDefault: Boolean
    ): Long {
        if (existingId > 0L) return existingId
        if (name.isBlank()) return if (allowDefault) options.defaultAccountId else 0L
        val trimmed = name.trim()
        val key = trimmed.lowercase(Locale.ROOT)
        if (key in created) return created[key] ?: 0L
        val account = Account(
            bookId = options.bookId,
            name = trimmed,
            type = AccountType.CUSTOM,
            initialBalanceFen = 0L,
            balanceFen = 0L
        )
        val id = accountRepository.insert(account).getOrNull() ?: return 0L
        if (id <= 0L) return 0L
        created[key] = id
        return id
    }

    private fun categoryCacheKey(bookId: Long, kind: CategoryKind, name: String): String {
        val normalized = name.trim().replace(WHITESPACE, " ").lowercase(Locale.ROOT)
        return "$bookId|${kind.code}|$normalized"
    }

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}
