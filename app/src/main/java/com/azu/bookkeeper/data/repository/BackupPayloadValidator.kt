package com.azu.bookkeeper.data.repository

/**
 * R02：备份快照恢复前校验（纯函数，JVM 可测）。
 *
 * 1. 主键不重复；
 * 2. 外键引用必须指向快照内存在的记录；
 * 3. 每个账户 balanceFen == initialBalanceFen + 该账户全部流水净变动。
 */
internal object BackupPayloadValidator {

/**
 * 恢复前校验：
 * 1. 主键不重复；
 * 2. 外键引用都指向快照内存在的记录（跨账本/悬空引用直接拒绝）；
 * 3. 每个账户的 balanceFen 必须等于 initialBalanceFen + 该账户全部流水的净变动，
 *    防止把余额和流水对不上的快照恢复进库。
 */
fun validate(payload: BackupPayload): List<String> {
    val issues = ArrayList<String>()
    fun dupes(ids: List<Long>): Boolean = ids.size != ids.toSet().size
    val bookIds = payload.books.map { it.bookId }.toSet()
    val billIds = payload.bills.map { it.billId }.toSet()
    val categoryIds = payload.categories.map { it.categoryId }.toSet()
    val accountIds = payload.accounts.map { it.accountId }.toSet()
    val tagIds = payload.tags.map { it.tagId }.toSet()
    val debtIds = payload.debts.map { it.debtId }.toSet()
    val installmentIds = payload.installments.map { it.installmentId }.toSet()
    val recurringTemplateIds = payload.recurringTemplates.map { it.templateId }.toSet()
    val imageIds = payload.billImages.map { it.imageId }.toSet()

    if (payload.books.any { it.bookId <= 0L } || dupes(payload.books.map { it.bookId })) issues += "账本主键异常"
    if (payload.bills.any { it.billId <= 0L } || dupes(payload.bills.map { it.billId })) issues += "账单主键异常"
    if (dupes(payload.categories.map { it.categoryId })) issues += "分类主键重复"
    if (dupes(payload.accounts.map { it.accountId })) issues += "账户主键重复"
    if (dupes(payload.tags.map { it.tagId })) issues += "标签主键重复"
    if (hasDupes(payload.refunds.map { it.refundId })) issues += "退款主键重复"
    if (hasDupes(payload.reimbursements.map { it.reimbursementId })) issues += "报销主键重复"
    if (hasDupes(payload.debts.map { it.debtId })) issues += "债务主键重复"
    if (hasDupes(payload.debtRepayments.map { it.repaymentId })) issues += "还款主键重复"
    if (hasDupes(payload.installments.map { it.installmentId })) issues += "分期主键重复"
    if (hasDupes(payload.installmentPayments.map { it.paymentId })) issues += "分期还款主键重复"
    if (hasDupes(payload.annualBudgets.map { it.budgetId })) issues += "年度预算主键重复"
    if (hasDupes(payload.recurringTemplates.map { it.templateId })) issues += "周期模板主键重复"
    if (hasDupes(payload.recurringOccurrences.map { it.occurrenceId })) issues += "周期发生记录主键重复"
    if (hasDupes(payload.billImages.map { it.imageId })) issues += "账单图片主键重复"

    payload.bills.forEach { bill ->
        if (bill.bookId !in bookIds) issues += "账单 #${bill.billId} 引用了不存在的账本 ${bill.bookId}"
        if (bill.categoryId != 0L && bill.categoryId !in categoryIds) {
            issues += "账单 #${bill.billId} 引用了不存在的分类 ${bill.categoryId}"
        }
        if (bill.accountFrom != 0L && bill.accountFrom !in accountIds) {
            issues += "账单 #${bill.billId} 引用了不存在的账户 ${bill.accountFrom}"
        }
        if (bill.accountTo != 0L && bill.accountTo !in accountIds) {
            issues += "账单 #${bill.billId} 引用了不存在的转入账户 ${bill.accountTo}"
        }
    }
    payload.accounts.forEach { if (it.bookId !in bookIds) issues += "账户 #${it.accountId} 引用了不存在的账本 ${it.bookId}" }
    payload.categories.forEach { category ->
        if (category.bookId !in bookIds) issues += "分类 #${category.categoryId} 引用了不存在的账本"
        if (category.parentId != 0L && category.parentId !in categoryIds) {
            issues += "分类 #${category.categoryId} 引用了不存在的父分类 ${category.parentId}"
        }
    }
    payload.tags.forEach { if (it.bookId !in bookIds) issues += "标签 #${it.tagId} 引用了不存在的账本" }
    payload.budgets.forEach { if (it.bookId !in bookIds) issues += "预算引用了不存在的账本 ${it.bookId}" }
    payload.billImages.forEach {
        if (it.billId !in billIds) issues += "账单图片 #${it.imageId} 引用了不存在的账单 ${it.billId}"
    }
    payload.billTagCrossRefs.forEach {
        if (it.billId !in billIds || it.tagId !in tagIds) issues += "标签关联引用了不存在的账单或标签"
    }
    payload.refunds.forEach {
        if (it.bookId !in bookIds) issues += "退款 #${it.refundId} 引用了不存在的账本"
        if (it.sourceBillId != 0L && it.sourceBillId !in billIds) issues += "退款 #${it.refundId} 引用了不存在的账单"
    }
    payload.reimbursements.forEach {
        if (it.bookId !in bookIds) issues += "报销 #${it.reimbursementId} 引用了不存在的账本"
        if (it.sourceBillId != 0L && it.sourceBillId !in billIds) issues += "报销 #${it.reimbursementId} 引用了不存在的账单"
        if (it.incomeBillId != 0L && it.incomeBillId !in billIds) issues += "报销 #${it.reimbursementId} 引用了不存在的入账账单"
        if (it.accountId != 0L && it.accountId !in accountIds) issues += "报销 #${it.reimbursementId} 引用了不存在的账户"
    }
    payload.debts.forEach {
        if (it.bookId !in bookIds) issues += "债务 #${it.debtId} 引用了不存在的账本"
        if (it.accountId != 0L && it.accountId !in accountIds) issues += "债务 #${it.debtId} 引用了不存在的账户"
    }
    payload.debtRepayments.forEach {
        if (it.debtId !in debtIds) issues += "还款 #${it.repaymentId} 引用了不存在的债务 ${it.debtId}"
        if (it.billId != 0L && it.billId !in billIds) issues += "还款 #${it.repaymentId} 引用了不存在的账单"
    }
    payload.installments.forEach {
        if (it.bookId !in bookIds) issues += "分期 #${it.installmentId} 引用了不存在的账本"
        if (it.accountId != 0L && it.accountId !in accountIds) issues += "分期 #${it.installmentId} 引用了不存在的账户"
        if (it.categoryId != 0L && it.categoryId !in categoryIds) issues += "分期 #${it.installmentId} 引用了不存在的分类"
    }
    payload.installmentPayments.forEach {
        if (it.installmentId !in installmentIds) issues += "分期还款 #${it.paymentId} 引用了不存在的分期"
        if (it.billId != 0L && it.billId !in billIds) issues += "分期还款 #${it.paymentId} 引用了不存在的账单"
    }
    payload.annualBudgets.forEach { if (it.bookId !in bookIds) issues += "年度预算引用了不存在的账本" }
    payload.recurringTemplates.forEach {
        if (it.bookId !in bookIds) issues += "周期模板 #${it.templateId} 引用了不存在的账本"
        if (it.categoryId != 0L && it.categoryId !in categoryIds) issues += "周期模板 #${it.templateId} 引用了不存在的分类"
        if (it.accountFrom != 0L && it.accountFrom !in accountIds) issues += "周期模板 #${it.templateId} 引用了不存在的账户"
        if (it.accountTo != 0L && it.accountTo !in accountIds) issues += "周期模板 #${it.templateId} 引用了不存在的转入账户"
        if (it.anchorBillId != 0L && it.anchorBillId !in billIds) issues += "周期模板 #${it.templateId} 引用了不存在的锚点账单"
    }
    payload.recurringOccurrences.forEach {
        if (it.templateId !in recurringTemplateIds) issues += "周期发生记录 #${it.occurrenceId} 引用了不存在的模板"
        if (it.billId != 0L && it.billId !in billIds) issues += "周期发生记录 #${it.occurrenceId} 引用了不存在的账单"
    }
    if (hasDupes(payload.platforms.map { it.rowId })) issues += "平台主键重复"
    if (hasDupes(payload.pageSignatures.map { it.rowId })) issues += "页面签名主键重复"
    if (hasDupes(payload.unknownPages.map { it.rowId })) issues += "未知页面主键重复"
    payload.pageSignatures.forEach { signature ->
        if (payload.platforms.isNotEmpty() &&
            payload.platforms.none { it.platformId == signature.platformId }
        ) {
            issues += "页面签名 ${signature.signatureId} 引用了不存在的平台 ${signature.platformId}"
        }
    }

    // 余额一致性：balanceFen == initialBalanceFen + Σ流水净变动
    val deltas = HashMap<Long, Long>()
    payload.bills.forEach { bill ->
        BalanceMath.netDeltas(bill.billType, bill.amountFen, bill.accountFrom, bill.accountTo)
            .forEach { (accountId, delta) -> deltas[accountId] = (deltas[accountId] ?: 0L) + delta }
    }
    payload.accounts.forEach { account ->
        val expected = account.initialBalanceFen + (deltas[account.accountId] ?: 0L)
        if (account.balanceFen != expected) {
            issues += "账户「${account.name}」余额 ${account.balanceFen} 与流水重算值 $expected 不一致"
        }
    }
    return issues
}

private fun hasDupes(ids: List<Long>): Boolean = ids.size != ids.toSet().size

}
