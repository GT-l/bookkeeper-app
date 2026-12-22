package com.azu.bookkeeper.domain.repository

import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.RecurringTemplate
import java.time.LocalDate

/** 一次周期账单补跑的结果：成功生成条数 + 失败模板数（失败模板保留 lastError，下次重试）。 */
data class RecurringRunResult(
    val created: Int = 0,
    val failedTemplates: Int = 0
)

interface RecurringRepository {

    /** 用户保存账单后同步周期模板：cycleType=NONE 删除模板；否则建立/更新模板并登记锚点发生记录。 */
    suspend fun syncFromBill(billId: Long, bill: Bill): Result<Unit>

    /** 扫描全部账本的全部启用模板，补跑从锚点到 [todayDate]（含）之间缺失的发生日期。 */
    suspend fun generateDue(todayDate: LocalDate): Result<RecurringRunResult>

    suspend fun findTemplateByAnchorBill(billId: Long): Result<RecurringTemplate?>
}
