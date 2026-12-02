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
    val appVersion: String = ""
)

/**
 * 用户上报「记错了」：先删账单，再写误记反馈。
 * 删除失败绝不写反馈，避免账还在却被统计为误记、污染自适应数据。
 */
class ReportMisrecordUseCase @Inject constructor(
    private val deleteBill: DeleteBillUseCase,
    private val feedbackDao: RecognitionFeedbackDao
) {

    suspend operator fun invoke(request: MisrecordRequest): Result<Unit> {
        if (request.billId <= 0L) {
            return Result.Error(AppError.Validation(code = "E_FB_001", userMessage = "账单不存在"))
        }

        val deleteResult = deleteBill(request.billId)
        if (deleteResult is Result.Error) return deleteResult
        if (deleteResult is Result.Loading) return deleteResult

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
            // 账单已删除，如实告知：错误码归类到反馈族，文案保留「删除成功但反馈失败」的语义。
            val classified = AppError.from(throwable)
            return Result.Error(
                AppError.Database(
                    code = "E_FB_002",
                    userMessage = "账单已删除成功，但反馈写入失败，请稍后重试",
                    cause = classified.cause ?: throwable
                )
            )
        }
        return Result.Success(Unit)
    }
}
