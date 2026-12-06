package com.azu.bookkeeper.automation.feedback

import com.azu.bookkeeper.data.local.db.dao.RecognitionFeedbackDao
import javax.inject.Inject
import javax.inject.Singleton

/**
 * v1.5.0：页面级反馈处置动作的统一查询入口。
 *
 * 原本这段逻辑只存在于 [com.azu.bookkeeper.automation.verify.VerificationController#pageAction]，
 * 现在「已学习页面自动触发」也要先问同一个问题：
 * 用户是否已经在这个页面纠正过 / 明确说过「别自动记」？
 *
 * 只读反馈明细，不修改任何状态；判定算法仍在纯函数 [FeedbackAdaptionPolicy] 中。
 */
@Singleton
class PageFeedbackEvaluator @Inject constructor(
    private val feedbackDao: RecognitionFeedbackDao
) {

    suspend fun actionFor(
        packageName: String,
        rawText: String,
        nowMs: Long = System.currentTimeMillis()
    ): FeedbackAdaptionPolicy.Action {
        val hash = PageFingerprint.of(packageName, rawText)
        val records = runCatching {
            feedbackDao.listByHash(hash).map { entity ->
                FeedbackAdaptionPolicy.FeedbackRecord(
                    pageHash = entity.pageHash,
                    wrong = entity.feedbackType == "wrong",
                    timeMs = entity.eventTime
                )
            }
        }.getOrDefault(emptyList())
        val stats = FeedbackAdaptionPolicy.fold(records, nowMs)[hash]
            ?.let { FeedbackAdaptionPolicy.expire(it, nowMs) }
            ?: FeedbackAdaptionPolicy.PageStats()
        return FeedbackAdaptionPolicy.evaluate(stats, nowMs)
    }
}
