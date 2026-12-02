package com.azu.bookkeeper.domain.usecase.finance

import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.ReimburseStatus
import com.azu.bookkeeper.domain.model.Reimbursement
import com.azu.bookkeeper.domain.model.Refund
import javax.inject.Inject

/** 从既有订单登记资金往来的目标类型。 */
enum class FinanceRegisterType(val label: String) {
    REFUND("退款"),
    REIMBURSE("报销")
}

/**
 * v1.4.1：把「最近订单」批量登记为资金往来时使用的纯构造函数。
 *
 * 为什么只有退款和报销：
 * - 退款：原支出确实退回来一部分，生成一笔关联原账单的回款收入，语义正确；
 * - 报销：只登记「垫付待到账」，到账前不生成任何账单，不会与已有订单重复；
 * - 债务 / 分期：AddDebtUseCase / AddInstallmentUseCase 会**再生成一笔账单**，
 *   而用户勾选的订单本身已经在账本里，批量登记会造成同额双记。
 *   按「宁可漏记不可错记」原则，本入口不支持这两类，需要用户去对应页面单独登记。
 *
 * 备注一律沿用项目约定「标签 · 主体」并截断到 80 字；商户名取自 Bill.remark
 * （本项目商户名承载在 remark 中），空备注用「原订单」兜底，不猜测内容。
 */
object FinanceEntryFactory {
    fun subject(bill: Bill): String = bill.remark.trim().ifEmpty { "原订单" }.take(80)

    fun refund(bill: Bill, nowMs: Long): Refund = Refund(
        bookId = bill.bookId,
        sourceBillId = bill.billId,
        amountFen = bill.amountFen,
        refundTime = nowMs,
        reason = "由最近订单登记"
    )

    fun reimbursement(bill: Bill): Reimbursement = Reimbursement(
        bookId = bill.bookId,
        title = "报销 · ${subject(bill)}".take(80),
        amountFen = bill.amountFen,
        status = ReimburseStatus.PENDING,
        sourceBillId = bill.billId,
        accountId = bill.accountFrom
    )
}

/** 批量登记结果：逐笔独立，一笔失败不影响其它笔。 */
data class FinanceRegisterResult(
    val succeeded: Int = 0,
    val failed: Int = 0,
    val messages: List<String> = emptyList()
)

/**
 * v1.4.1：多选最近订单 → 一键登记为对应资金往来。
 *
 * 复用既有的 AddRefundUseCase / AddReimbursementUseCase，不绕过退款累计限额、
 * 不绕过备注格式、不直接写 DAO。每笔退款时间错开 1 秒，避免 dedupKey
 * （账本 + 秒级时间 + 金额 + 账户 + 归一化备注）相同导致 REPLACE 互相覆盖。
 */
class BatchRegisterFinanceUseCase @Inject constructor(
    private val addRefund: AddRefundUseCase,
    private val addReimbursement: AddReimbursementUseCase
) {
    suspend operator fun invoke(
        bills: List<Bill>,
        type: FinanceRegisterType
    ): FinanceRegisterResult {
        if (bills.isEmpty()) {
            return FinanceRegisterResult(messages = listOf("请先勾选订单"))
        }
        val now = System.currentTimeMillis()
        var succeeded = 0
        var failed = 0
        val messages = mutableListOf<String>()

        bills.forEachIndexed { index, bill ->
            if (bill.amountFen <= 0L) {
                failed++
                messages += "${FinanceEntryFactory.subject(bill)}：金额无效"
                return@forEachIndexed
            }
            val at = now - index * 1_000L
            val result = when (type) {
                FinanceRegisterType.REFUND -> addRefund(FinanceEntryFactory.refund(bill, at))
                FinanceRegisterType.REIMBURSE -> addReimbursement(FinanceEntryFactory.reimbursement(bill))
            }
            when (result) {
                is Result.Success -> succeeded++
                is Result.Error -> {
                    failed++
                    messages += "${FinanceEntryFactory.subject(bill)}：${result.error.userMessage}"
                }
            }
        }
        return FinanceRegisterResult(succeeded, failed, messages)
    }
}
