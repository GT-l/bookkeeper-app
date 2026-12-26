package com.azu.bookkeeper.data.repository

import androidx.room.withTransaction
import com.azu.bookkeeper.core.Constants
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.AppError
import com.azu.bookkeeper.data.local.db.dao.receiptDecision
import com.azu.bookkeeper.automation.dedup.ReceiptMatch
import com.azu.bookkeeper.core.chunkedBySize
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.core.getOrDefault
import com.azu.bookkeeper.core.normalizeRemark
import com.azu.bookkeeper.core.safeResult
import com.azu.bookkeeper.data.local.db.BookkeeperDatabase
import com.azu.bookkeeper.data.local.db.dao.AccountDao
import com.azu.bookkeeper.data.local.db.dao.BillDao
import com.azu.bookkeeper.data.local.db.dao.CaptureDao
import com.azu.bookkeeper.data.local.db.entity.BillEntity
import com.azu.bookkeeper.data.mapper.toDomain
import com.azu.bookkeeper.data.mapper.toDomainBills
import com.azu.bookkeeper.data.mapper.toEntity
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillQuery
import com.azu.bookkeeper.domain.model.ReportEntry
import com.azu.bookkeeper.domain.model.BillSource
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.CaptureEventStatus
import com.azu.bookkeeper.domain.model.CategoryAmount
import com.azu.bookkeeper.domain.model.DedupKey
import com.azu.bookkeeper.domain.model.MonthTotals
import com.azu.bookkeeper.domain.repository.BillRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 账单仓储实现。
 *
 * 架构 N4 / §9.5：所有新增、修改、删除、导入的余额变更均收敛到
 * addWithBalanceTx / updateWithBalanceTx / deleteWithBalanceTx / bulkInsert 四个事务入口，
 * 每个入口内部通过 Room.withTransaction 保证「账单 + 账户余额」原子提交。
 */
@Singleton
class BillRepositoryImpl @Inject constructor(
    private val database: BookkeeperDatabase,
    private val billDao: BillDao,
    private val accountDao: AccountDao,
    private val captureDao: CaptureDao,
    private val automationSettings: com.azu.bookkeeper.data.local.datastore.AutomationSettingsDataStore,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : BillRepository {

    override fun observeReportEntries(bookId: Long, startMillis: Long, endMillis: Long): Flow<List<ReportEntry>> =
        billDao.observeReportRows(bookId, startMillis, endMillis, BillSource.ADJUSTMENT.code)

    override fun observeBills(bookId: Long): Flow<List<Bill>> =
        billDao.observeByBook(bookId).map { entities -> entities.toDomainBills() }.flowOn(ioDispatcher)

    override fun observeRecentBills(bookId: Long, limit: Int): Flow<List<Bill>> =
        billDao.observeRecent(bookId, limit).map { entities -> entities.toDomainBills() }.flowOn(ioDispatcher)

    override fun observeMonthTotals(
        bookId: Long,
        startMillis: Long,
        endMillis: Long
    ): Flow<MonthTotals> =
        billDao.observeMonthTotals(
            bookId = bookId,
            startMillis = startMillis,
            endMillis = endMillis,
            excludedSource = BillSource.ADJUSTMENT.code
        ).map { row -> MonthTotals(incomeFen = row.incomeFen, expenseFen = row.expenseFen) }

    override fun observeBillStamp(bookId: Long): Flow<Int> = billDao.observeCountByBook(bookId)

    override suspend fun getBill(billId: Long): Result<Bill?> = safeResult {
        withContext(ioDispatcher) { billDao.findById(billId)?.toDomain() }
    }

    override suspend fun addWithBalanceTx(
        bill: Bill,
        sourceEventId: Long?,
        terminalStatus: CaptureEventStatus
    ): Result<Long> {
        var decision = ReceiptMatch.Decision.NEW
        val result = safeResult {
            withContext(ioDispatcher) {
                val entity = bill.normalized().toEntity()
                val auto = bill.source == BillSource.AUTO_CAPTURE &&
                    bill.verifyStatus == com.azu.bookkeeper.domain.model.VerifyStatus.AUTO_PASSED &&
                    terminalStatus == CaptureEventStatus.CONSUMED_AUTO
                // 校对与自动提交可能同时完成。允许确认疑似同额交易，禁止确认已存在的相同单号。
                val confirmedReceipt = bill.source == BillSource.AUTO_CAPTURE && !auto &&
                    ReceiptMatch.ids(bill.ocrRawText).isNotEmpty()
                val smsWindow = if (auto || confirmedReceipt) automationSettings.receiptSmsWindowMs() else null
                database.withTransaction {
                    // 读屏、通知、短信可能同时到达。最终判断与余额变更必须串行。
                    if (smsWindow != null) {
                        decision = billDao.receiptDecision(bill, smsWindow)
                        if (confirmedReceipt && decision == ReceiptMatch.Decision.REVIEW) decision = ReceiptMatch.Decision.NEW
                        if (decision != ReceiptMatch.Decision.NEW) return@withTransaction 0L
                    }
                    val billId = billDao.insert(entity)
                    applyDeltas(entity.netDeltas())
                    if (sourceEventId != null) {
                        check(captureDao.markStatus(sourceEventId, terminalStatus.code) > 0) {
                            "capture event $sourceEventId not found"
                        }
                    }
                    billId
                }
            }
        }
        return when (decision) {
            ReceiptMatch.Decision.NEW -> result
            ReceiptMatch.Decision.SAME -> Result.Error(AppError.Validation(ReceiptMatch.DUPLICATE, "这笔交易已经记录"))
            ReceiptMatch.Decision.REVIEW -> Result.Error(AppError.Validation(ReceiptMatch.UNCERTAIN, "存在同额交易，请核对"))
        }
    }

    override suspend fun updateWithBalanceTx(bill: Bill): Result<Unit> = safeResult {
        withContext(ioDispatcher) {
            val normalized = bill.normalized()
            // R03：旧值读取、条件更新（校验影响恰好 1 行）与余额差额调整全部放进同一个事务；
            // 并发删除/改额交错时后到者读到旧值也只会影响 0 行 → 整体回滚，绝不二次调余额。
            database.withTransaction {
                val old = billDao.findById(bill.billId)
                    ?: throw java.util.ConcurrentModificationException("账单已被删除，请刷新后重试")
                val updated = normalized.copy(
                    billId = bill.billId,
                    createAt = old.createAt
                ).toEntity()
                val affected = billDao.update(updated)
                if (affected != 1) {
                    throw java.util.ConcurrentModificationException("账单已被修改或删除，请刷新后重试")
                }
                applyDeltas(old.netDeltas().merge(updated.netDeltas(), reverseOld = true))
            }
        }
    }

    override suspend fun deleteWithBalanceTx(billId: Long): Result<Unit> = safeResult {
        withContext(ioDispatcher) {
            // R03：读旧账、条件删除与余额回滚同一事务；删除影响 0 行（并发已删）直接冲突，
            // 绝不重复加回余额。
            database.withTransaction {
                val old = billDao.findById(billId)
                    ?: throw java.util.ConcurrentModificationException("账单已被删除，请刷新后重试")
                val affected = billDao.deleteById(billId)
                if (affected != 1) {
                    throw java.util.ConcurrentModificationException("账单已被删除，请刷新后重试")
                }
                applyDeltas(old.netDeltas().negated())
            }
        }
    }

    override suspend fun bulkInsert(bills: List<Bill>): Result<Int> = safeResult {
        withContext(ioDispatcher) {
            var inserted = 0
            bills.chunkedBySize(Constants.IMPORT_BATCH_SIZE).forEach { batch ->
                database.withTransaction {
                    batch.forEach { bill ->
                        val entity = bill.normalized().toEntity()
                        billDao.insert(entity)
                        applyDeltas(entity.netDeltas())
                        inserted++
                    }
                }
            }
            inserted
        }
    }

    override suspend fun findDuplicate(key: DedupKey): Result<Bill?> = safeResult {
        withContext(ioDispatcher) {
            // 库内账单写入前经 Bill.normalized() 归一化 remark，查询键必须同步归一化，
            // 否则连续空白差异会导致库内精确去重漏判（QA F-07）。
            billDao.findDuplicate(
                bookId = key.bookId,
                billTime = key.billTime,
                amountFen = key.amountFen,
                accountFrom = key.accountFrom,
                remark = key.remark.normalizeRemark(),
                billType = key.billType.code,
                accountTo = key.accountTo
            )?.toDomain()
        }
    }

    override suspend fun isCaptureEventHandled(eventId: Long): Boolean = safeResult {
        withContext(ioDispatcher) {
            val event = captureDao.findByEventId(eventId)
            // 只有「已生成账单」的终态才算已补记；DISCARDED（被去重丢掉 / 用户主动丢弃）
            // 并没有建单，必须允许通过快捷补记重新录入，且文案不应谎称「该笔已补记」（QA F-09）。
            event == null || when (CaptureEventStatus.fromCode(event.status)) {
                CaptureEventStatus.CONSUMED_AUTO, CaptureEventStatus.USER_CORRECTED -> true
                else -> false
            }
        }
    }.getOrDefault(true)

    override suspend fun findDuplicateInTimeRange(
        bookId: Long,
        amountFen: Long,
        accountFrom: Long,
        startMillis: Long,
        endMillis: Long
    ): Result<Bill?> = safeResult {
        withContext(ioDispatcher) {
            billDao.findDuplicateInTimeRange(
                bookId = bookId,
                amountFen = amountFen,
                accountFrom = accountFrom,
                start = startMillis,
                end = endMillis
            )?.toDomain()
        }
    }

    override suspend fun search(query: BillQuery): Result<List<Bill>> = safeResult {
        withContext(ioDispatcher) {
            val keyword = query.keyword.trim()
            require(query.limit >= 0 && query.offset >= 0)
            if (query.limit == 0) return@withContext emptyList()
            if (query.sortDescending && keyword.isEmpty() && query.billType == null &&
                query.categoryIds.isEmpty() && query.accountIds.isEmpty() && query.tagIds.isEmpty() &&
                query.sources.isEmpty() && query.minAmountFen == null && query.maxAmountFen == null
            ) {
                return@withContext billDao.queryPaged(query.bookId, query.startMillis, query.endMillis,
                    query.limit, query.offset).toDomainBills()
            }
            // 复杂筛选保留 Kotlin 的 Unicode 忽略大小写语义，复用数据库顺序，延迟 JSON 解析。
            val rows = billDao.findByTimeRange(query.bookId, query.startMillis, query.endMillis)
            (if (query.sortDescending) rows else rows.asReversed()).asSequence()
                .filter { bill ->
                    keyword.isEmpty() ||
                        bill.remark.contains(keyword, ignoreCase = true) ||
                        bill.ocrRawText.contains(keyword, ignoreCase = true)
                }
                .filter { query.billType == null || it.billType == query.billType.code }
                .filter { query.categoryIds.isEmpty() || it.categoryId in query.categoryIds }
                .filter { query.accountIds.isEmpty() || it.accountFrom in query.accountIds || it.accountTo in query.accountIds }
                .filter { query.sources.isEmpty() || BillSource.fromCode(it.source) in query.sources }
                .filter { query.minAmountFen == null || it.amountFen >= query.minAmountFen }
                .filter { query.maxAmountFen == null || it.amountFen <= query.maxAmountFen }
                .map { it.toDomain() }
                .filter { query.tagIds.isEmpty() || it.tagIds.any { id -> id in query.tagIds } }
                .drop(query.offset).take(query.limit).toList()
        }
    }

    override suspend fun countByTimeRange(bookId: Long, startMillis: Long, endMillis: Long): Result<Int> =
        safeResult { billDao.countByTimeRange(bookId, startMillis, endMillis) }

    override suspend fun findByTimeRange(
        bookId: Long,
        startMillis: Long,
        endMillis: Long
    ): Result<List<Bill>> = safeResult {
        withContext(ioDispatcher) {
            billDao.findByTimeRange(bookId, startMillis, endMillis).toDomainBills()
        }
    }

    override suspend fun findRecentCategoryIdByTag(bookId: Long, tagId: Long): Result<Long?> = safeResult {
        withContext(ioDispatcher) { billDao.findRecentCategoryIdByTag(bookId, tagId) }
    }

    override suspend fun sumByCategory(
        bookId: Long,
        type: BillType,
        startMillis: Long,
        endMillis: Long
    ): Result<List<CategoryAmount>> = safeResult {
        withContext(ioDispatcher) {
            val rows = billDao.sumByCategory(
                bookId = bookId,
                billType = type.code,
                startMillis = startMillis,
                endMillis = endMillis,
                excludedSource = BillSource.ADJUSTMENT.code
            )
            val total = rows.sumOf { it.totalFen }
            rows.map { row ->
                CategoryAmount(
                    categoryId = row.categoryId,
                    amountFen = row.totalFen,
                    count = row.count,
                    ratio = if (total > 0L) row.totalFen.toFloat() / total.toFloat() else 0f
                )
            }
        }
    }

    override suspend fun sumByType(
        bookId: Long,
        startMillis: Long,
        endMillis: Long
    ): Result<Map<BillType, Long>> = safeResult {
        withContext(ioDispatcher) {
            billDao.sumByType(bookId, startMillis, endMillis, BillSource.ADJUSTMENT.code)
                .associate { BillType.fromCode(it.billType) to it.totalFen }
        }
    }

    override suspend fun findBySource(bookId: Long, source: BillSource): Result<List<Bill>> =
        safeResult {
            withContext(ioDispatcher) {
                billDao.findBySource(bookId, source.code).toDomainBills()
            }
        }

    // ---------------- 事务内部工具 ----------------

    private suspend fun applyDeltas(deltas: Map<Long, Long>) {
        deltas.forEach { (accountId, delta) ->
            if (delta != 0L) {
                val affected = accountDao.updateBalance(accountId, delta)
                if (affected <= 0) {
                    throw IllegalStateException("account $accountId not found, delta=$delta")
                }
            }
        }
    }

    /** 统一秒级时间与备注，确保去重键一致。 */
    private fun Bill.normalized(): Bill = copy(
        billTime = DateTimeUtils.truncateToSecond(billTime),
        remark = remark.normalizeRemark(),
        updateAt = DateTimeUtils.nowMillis()
    )

    /** 一条 bill 对所有账户造成的净余额变动（实现见 [BalanceMath]）。 */
    private fun BillEntity.netDeltas(): Map<Long, Long> =
        BalanceMath.netDeltas(billType, amountFen, accountFrom, accountTo)

    private fun Map<Long, Long>.negated(): Map<Long, Long> = BalanceMath.negated(this)

    /**
     * 修改账单时：旧账单的净变动取反 + 新账单的净变动。
     * 即使账户发生变更（A→B）也能正确回滚 A 并调整 B。
     */
    private fun Map<Long, Long>.merge(newDeltas: Map<Long, Long>, reverseOld: Boolean): Map<Long, Long> =
        BalanceMath.merge(this, newDeltas, reverseOld)
}
