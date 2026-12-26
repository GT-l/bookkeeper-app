package com.azu.bookkeeper.domain.usecase.feedback

import com.azu.bookkeeper.automation.feedback.PageFingerprint
import com.azu.bookkeeper.core.AppError
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.data.local.db.dao.RecognitionFeedbackDao
import com.azu.bookkeeper.data.local.db.entity.RecognitionFeedbackEntity
import com.azu.bookkeeper.domain.usecase.bill.DeleteBillUseCase
import javax.inject.Inject

/** 「记错了」上报请求：billId 指向要删除的账单，其余字段用于反馈归因。 */
data class MisrecordRequest(
    val billId: Long,
    val packageName: String,
    val rawText: String,
    val sourcePage: String,
    val signatureId: String = "",
    val platformId: String = "",
    val eventTime: Long = System.currentTimeMillis(),
    val appVersion: String = "",
    /**
     * v1.4.3：确认弹窗里点「记错了」时还没有生成账单，只需要登记负反馈。
     * 默认 true 保持原有「先删账单再写反馈」的语义；仅确认弹窗路径显式传 false + billId=0。
     */
    val deleteRecordedBill: Boolean = true
)

/**
 * 用户上报「记错了」：先删账单，再写误记反馈。
 * 删除失败绝不写反馈，避免账还在却被统计为误记、污染自适应数据。
 *
 * v1.4.3：确认弹窗（「要记下这一笔吗？」）里用户点「记错了」时，账单尚未入账，
 * 此时 [MisrecordRequest.deleteRecordedBill] 为 false —— 跳过删除、只写同一条反馈，
 * 让这条纠错和首页删除 / 成功卡片「记错了」走同一张表、同一套滑动窗口判定。
 */
class ReportMisrecordUseCase @Inject constructor(
    private val deleteBill: DeleteBillUseCase,
    private val feedbackDao: RecognitionFeedbackDao
) {

    suspend operator fun invoke(request: MisrecordRequest): Result<Unit> {
        if (request.billId > 0L) {
            val deleteResult = deleteBill(request.billId)
            if (deleteResult is Result.Error) return deleteResult
            if (deleteResult is Result.Loading) return deleteResult
        } else if (request.deleteRecordedBill) {
            return Result.Error(AppError.Validation(code = "E_FB_001", userMessage = "账单不存在"))
        }

        com.azu.bookkeeper.automation.dedup.ScreenRepeatGuard.shared.rejected(
            request.packageName, request.rawText, System.currentTimeMillis()
        )
        val feedback = RecognitionFeedbackEntity(
            pageHash = PageFingerprint.of(request.packageName, request.rawText),
            packageName = request.packageName,
            platformId = request.platformId,
            signatureId = request.signatureId,
            sourcePage = request.sourcePage,
            billId = request.billId,
            feedbackType = "wrong",
            eventTime = request.eventTime,
            appVersion = request.appVersion
        )

        try {
            feedbackDao.insert(feedback)
        } catch (throwable: Throwable) {
            // 删除路径：账单已删除，如实告知；确认弹窗路径：没有账单，只提示反馈未记下。
            val classified = AppError.from(throwable)
            return Result.Error(
                AppError.Database(
                    code = "E_FB_002",
                    userMessage = if (request.billId > 0L) {
                        "账单已删除成功，但反馈写入失败，请稍后重试"
                    } else {
                        "这次先不记了，但反馈写入失败，请稍后重试"
                    },
                    cause = classified.cause ?: throwable
                )
            )
        }
        return Result.Success(Unit)
    }
}
