package com.azu.bookkeeper.data.repository

import androidx.room.withTransaction
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.core.normalizeRemark
import com.azu.bookkeeper.core.safeResult
import com.azu.bookkeeper.data.local.db.BookkeeperDatabase
import com.azu.bookkeeper.data.local.db.dao.AccountDao
import com.azu.bookkeeper.data.local.db.dao.BillDao
import com.azu.bookkeeper.data.local.db.dao.RecurringDao
import com.azu.bookkeeper.data.local.db.entity.RecurringOccurrenceEntity
import com.azu.bookkeeper.data.local.db.entity.RecurringTemplateEntity
import com.azu.bookkeeper.data.mapper.toEntity
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillSource
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.CycleType
import com.azu.bookkeeper.domain.model.RecurringSchedule
import com.azu.bookkeeper.domain.model.RecurringTemplate
import com.azu.bookkeeper.domain.repository.RecurringRepository
import com.azu.bookkeeper.domain.repository.RecurringRunResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 周期模板与发生记录仓储（R04）。
 *
 * - 模板与发生账单分离：bills 里是真实账单，recurring_templates 是规则，
 *   recurring_occurrences 以 (template_id, occurrence_date) 唯一索引保证同日重跑不重复。
 * - 每笔发生账单的「插入账单 + 账户余额变动 + 登记发生记录」在同一 Room 事务内提交，
 *   任何一步失败整笔回滚，错误写入模板 lastError，下次 Worker 自动重试。
 */
@Singleton
class RecurringRepositoryImpl @Inject constructor(
    private val database: BookkeeperDatabase,
    private val recurringDao: RecurringDao,
    private val billDao: BillDao,
    private val accountDao: AccountDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : RecurringRepository {

    override suspend fun syncFromBill(billId: Long, bill: Bill): Result<Unit> = safeResult {
        withContext(ioDispatcher) {
            database.withTransaction {
                val existing = recurringDao.findTemplateByAnchorBillId(billId)
                if (bill.cycleType == CycleType.NONE) {
                    if (existing != null) {
                        recurringDao.deleteOccurrencesByTemplate(existing.templateId)
                        recurringDao.deleteTemplate(existing.templateId)
                    }
                    return@withTransaction
                }
                val now = DateTimeUtils.nowMillis()
                val anchorTime = DateTimeUtils.truncateToSecond(bill.billTime)
                val remark = bill.remark.normalizeRemark()
                val templateId = if (existing != null) {
                    recurringDao.updateTemplate(
                        existing.copy(
                            bookId = bill.bookId,
                            billType = bill.billType.code,
                            amountFen = bill.amountFen,
                            categoryId = bill.categoryId,
                            accountFrom = bill.accountFrom,
                            accountTo = bill.accountTo,
                            remark = remark,
                            cycleType = bill.cycleType.code,
                            anchorTime = anchorTime,
                            endTime = bill.cycleEndTime,
                            enabled = true,
                            source = bill.source.code,
                            lastError = "",
                            updateAt = now
                        )
                    )
                    recurringDao.deleteOccurrencesByBillId(billId)
                    existing.templateId
                } else {
                    recurringDao.insertTemplate(
                        RecurringTemplateEntity(
                            bookId = bill.bookId,
                            billType = bill.billType.code,
                            amountFen = bill.amountFen,
                            categoryId = bill.categoryId,
                            accountFrom = bill.accountFrom,
                            accountTo = bill.accountTo,
                            remark = remark,
                            cycleType = bill.cycleType.code,
                            anchorTime = anchorTime,
                            endTime = bill.cycleEndTime,
                            anchorBillId = billId,
                            enabled = true,
                            source = bill.source.code,
                            createAt = now,
                            updateAt = now
                        )
                    )
                }
                recurringDao.insertOccurrence(
                    RecurringOccurrenceEntity(
                        templateId = templateId,
                        occurrenceDate = RecurringSchedule.dateKey(RecurringSchedule.localDate(anchorTime)),
                        billId = billId,
                        status = 1,
                        createdAt = now
                    )
                )
            }
        }
    }

    override suspend fun generateDue(todayDate: LocalDate): Result<RecurringRunResult> = safeResult {
        withContext(ioDispatcher) {
            var created = 0
            var failedTemplates = 0
            val templates = recurringDao.getAllTemplates().filter { it.enabled }
            for (template in templates) {
                val cycle = CycleType.fromCode(template.cycleType)
                if (cycle == CycleType.NONE) continue
                val dates = RecurringSchedule.occurrenceDates(
                    cycleType = cycle,
                    anchorTime = template.anchorTime,
                    endTime = template.endTime,
                    throughDate = todayDate
                )
                var templateFailed = false
                for (date in dates) {
                    val dateKey = RecurringSchedule.dateKey(date)
                    if (recurringDao.findOccurrence(template.templateId, dateKey) != null) continue
                    val occurrenceTime = RecurringSchedule.occurrenceTimeMillis(template.anchorTime, date)
                    try {
                        val inserted = database.withTransaction {
                            val latest = recurringDao.findTemplateById(template.templateId)
                            if (latest == null || !latest.enabled) return@withTransaction false
                            if (recurringDao.findOccurrence(template.templateId, dateKey) != null) {
                                return@withTransaction false
                            }
                            val now = DateTimeUtils.nowMillis()
                            val bill = Bill(
                                bookId = template.bookId,
                                billType = BillType.fromCode(template.billType),
                                amountFen = template.amountFen,
                                categoryId = template.categoryId,
                                accountFrom = template.accountFrom,
                                accountTo = template.accountTo,
                                billTime = DateTimeUtils.truncateToSecond(occurrenceTime),
                                remark = template.remark.normalizeRemark(),
                                source = BillSource.fromCode(template.source),
                                // 模板与发生记录分离：生成账单不再带周期属性，避免被当成新模板。
                                cycleType = CycleType.NONE,
                                createAt = now,
                                updateAt = now
                            )
                            val entity = bill.toEntity()
                            val billId = billDao.insert(entity)
                            BalanceMath.netDeltas(
                                entity.billType, entity.amountFen, entity.accountFrom, entity.accountTo
                            ).forEach { (accountId, delta) ->
                                if (delta != 0L) {
                                    val affected = accountDao.updateBalance(accountId, delta)
                                    if (affected != 1) {
                                        throw IllegalStateException("account $accountId not found")
                                    }
                                }
                            }
                            val occurrenceId = recurringDao.insertOccurrence(
                                RecurringOccurrenceEntity(
                                    templateId = template.templateId,
                                    occurrenceDate = dateKey,
                                    billId = billId,
                                    status = 1,
                                    createdAt = now
                                )
                            )
                            // 唯一索引冲突（并发重跑）→ 抛异常回滚账单与余额，避免重复入账。
                            if (occurrenceId == -1L) {
                                throw IllegalStateException("occurrence $dateKey already exists")
                            }
                            true
                        }
                        if (inserted) created++
                    } catch (e: Exception) {
                        templateFailed = true
                        runCatching {
                            recurringDao.updateLastError(template.templateId, e.message ?: "生成失败")
                        }
                    }
                }
                if (templateFailed) {
                    failedTemplates++
                } else if (template.lastError.isNotEmpty()) {
                    runCatching { recurringDao.updateLastError(template.templateId, "") }
                }
            }
            RecurringRunResult(created = created, failedTemplates = failedTemplates)
        }
    }

    override suspend fun findTemplateByAnchorBill(billId: Long): Result<RecurringTemplate?> = safeResult {
        withContext(ioDispatcher) {
            recurringDao.findTemplateByAnchorBillId(billId)?.toDomain()
        }
    }

    private fun RecurringTemplateEntity.toDomain(): RecurringTemplate = RecurringTemplate(
        templateId = templateId,
        bookId = bookId,
        billType = BillType.fromCode(billType),
        amountFen = amountFen,
        categoryId = categoryId,
        accountFrom = accountFrom,
        accountTo = accountTo,
        remark = remark,
        cycleType = CycleType.fromCode(cycleType),
        anchorTime = anchorTime,
        endTime = endTime,
        anchorBillId = anchorBillId,
        enabled = enabled,
        source = BillSource.fromCode(source),
        lastError = lastError,
        createAt = createAt,
        updateAt = updateAt
    )
}
