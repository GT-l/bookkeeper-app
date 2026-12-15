package com.azu.bookkeeper.domain.usecase.bill

import com.azu.bookkeeper.automation.classify.PurposeReclassifyPolicy
import com.azu.bookkeeper.automation.learning.PageTextAnnotationUseCase
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.core.getOrDefault
import com.azu.bookkeeper.data.local.db.dao.RuleDao
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.CategoryKind
import com.azu.bookkeeper.domain.repository.BillRepository
import com.azu.bookkeeper.domain.repository.CategoryRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * v1.5.5：把「已经入账但用途落在其他支出」的账单用当前学到的数据重新识别一遍，
 * 并负责把用户的确认结果写回账单 + 记住页面标注。
 *
 * 学到的数据全部来自本机已有表：
 * - page_text_annotations：识屏页面被标注过的用途分类；
 * - bills：同一账本里已归类的历史账单（商户前缀 → 分类）；
 * - category_rules：启用中的关键词规则；
 * - categories：当前账本的支出分类（不存在的用途不编造，交给界面新建）。
 */
@Singleton
class PurposeReclassifyUseCase @Inject constructor(
    private val billRepository: BillRepository,
    private val categoryRepository: CategoryRepository,
    private val annotations: PageTextAnnotationUseCase,
    private val updateBill: UpdateBillUseCase,
    private val ruleDao: RuleDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    data class Suggestion(
        val billId: Long,
        val categoryId: Long,
        val categoryName: String,
        val reason: String
    )

    data class ApplyResult(
        val updated: Int = 0,
        val learned: Int = 0
    )

    /**
     * @param currentCategoryId 这些账单当前所在的分类（通常是「其他支出」），结果不会建议它自己。
     */
    suspend fun suggest(
        bookId: Long,
        bills: List<Bill>,
        currentCategoryId: Long
    ): List<Suggestion> = withContext(ioDispatcher) {
        if (bookId <= 0L || bills.isEmpty()) return@withContext emptyList()
        val expenseCategories = categoryRepository.observeByBook(bookId, CategoryKind.EXPENSE).first()
        val refs = expenseCategories.map { PurposeReclassifyPolicy.CategoryRef(it.categoryId, it.name) }
        val excluded = setOf(currentCategoryId)
        val validIds = refs.map { it.categoryId }
            .filter { it > 0L && it !in excluded }
            .toSet()
        if (validIds.isEmpty()) return@withContext emptyList()

        val historyBills = billRepository
            .findByTimeRange(bookId, 0L, Long.MAX_VALUE)
            .getOrDefault(emptyList())
        val history = PurposeReclassifyPolicy.buildHistory(
            historyBills
                .filter { it.billType == BillType.EXPENSE && it.categoryId in validIds }
                .map { PurposeReclassifyPolicy.HistorySample(it.remark, it.categoryId) },
            validIds
        )
        val rules = runCatching { ruleDao.allRules() }.getOrNull().orEmpty()
            .map { PurposeReclassifyPolicy.RuleRef(it.keyword, it.categoryId, it.priority) }

        bills.mapNotNull { bill ->
            val pageRef = findPageCategory(bill, refs, validIds)
            val suggestion = PurposeReclassifyPolicy.suggest(
                remark = bill.remark,
                rawText = bill.ocrRawText,
                pageCategory = pageRef,
                history = history,
                categories = refs,
                rules = rules,
                excludedCategoryIds = excluded
            ) ?: return@mapNotNull null
            Suggestion(
                billId = bill.billId,
                categoryId = suggestion.categoryId,
                categoryName = suggestion.categoryName,
                reason = suggestion.reason
            )
        }
    }

    /**
     * 把选中的账单归到 [categoryId]，并记住用户标注：
     * - 改账单分类（走 UpdateBillUseCase，余额差为 0 不改账户）；
     * - 有识屏来源包名 + 原文的账单，把分类写进页面标注（下次识屏直接复用）。
     */
    suspend fun applyCategory(
        bookId: Long,
        bills: List<Bill>,
        categoryId: Long,
        categoryName: String
    ): ApplyResult = withContext(ioDispatcher) {
        if (bookId <= 0L || categoryId <= 0L || bills.isEmpty()) return@withContext ApplyResult()
        var updated = 0
        var learned = 0
        bills.forEach { bill ->
            if (bill.categoryId != categoryId) {
                val ok = updateBill(bill.copy(categoryId = categoryId)) is Result.Success
                if (!ok) return@forEach
                updated++
            }
            if (bill.sourcePackage.isNotBlank() && bill.ocrRawText.isNotBlank()) {
                val remembered = runCatching {
                    annotations.rememberPurpose(
                        packageName = bill.sourcePackage,
                        rawText = bill.ocrRawText,
                        categoryId = categoryId,
                        categoryName = categoryName
                    )
                }.getOrNull() == true
                if (remembered) learned++
            }
        }
        ApplyResult(updated = updated, learned = learned)
    }

    private suspend fun findPageCategory(
        bill: Bill,
        refs: List<PurposeReclassifyPolicy.CategoryRef>,
        validIds: Set<Long>
    ): PurposeReclassifyPolicy.CategoryRef? {
        if (bill.sourcePackage.isBlank() || bill.ocrRawText.isBlank()) return null
        val annotation = runCatching {
            annotations.findForPage(bill.sourcePackage, bill.ocrRawText)
        }.getOrNull() ?: return null
        val byId = annotation.purposeTagId.takeIf { it in validIds }
            ?.let { id -> refs.firstOrNull { it.categoryId == id } }
        if (byId != null) return byId
        val name = PurposeReclassifyPolicy.normalize(annotation.purposeTagName)
        if (name.isEmpty()) return null
        return refs.firstOrNull { it.categoryId in validIds && PurposeReclassifyPolicy.normalize(it.name) == name }
    }
}
