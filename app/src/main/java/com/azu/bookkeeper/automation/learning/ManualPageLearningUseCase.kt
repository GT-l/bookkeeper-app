package com.azu.bookkeeper.automation.learning

import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer
import com.azu.bookkeeper.automation.feedback.PageFingerprint
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.data.local.db.dao.ManualCapturePageDao
import com.azu.bookkeeper.data.local.db.entity.ManualCapturePageEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * v1.5.0：记录用户「主动识屏且成功抽到金额」的页面，并在达到门槛后开启自动触发。
 *
 * 触发点只有一个：LightweightCapture 成功走完节点识别（不是 OCR 兜底）后调用。
 * 这样学习到的指纹与后续无障碍轮询读到的页面结构一致，误学习的概率最低。
 */
@Singleton
class ManualPageLearningUseCase @Inject constructor(
    private val dao: ManualCapturePageDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    /**
     * @return true 表示本次恰好跨过学习门槛（调用方可据此做一次性提示）
     */
    suspend fun record(
        packageName: String,
        rawText: String,
        parentHash: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = withContext(ioDispatcher) {
        val pkg = PaymentScreenRecognizer.normalizePackage(packageName)
        if (pkg.isBlank() || rawText.isBlank()) return@withContext false
        // v1.5.4：用「上级页 + 当前页」联合指纹作为学习键；上级页缺失时退化为单页指纹。
        val currentHash = PageFingerprint.of(pkg, rawText)
        val hash = AdjacentPagePolicy.jointHash(parentHash, currentHash)
        val existing = runCatching { dao.findByHash(hash) }.getOrNull()
        val previous = existing?.let {
            ManualPageLearningPolicy.Snapshot(
                sampleCount = it.sampleCount,
                firstSeenAt = it.firstSeenAt,
                lastSeenAt = it.lastSeenAt,
                learned = it.learned
            )
        }
        val next = ManualPageLearningPolicy.onManualCapture(previous, nowMs)
        val becameLearned = next.learned && existing?.learned != true
        val saved = runCatching {
            dao.upsert(
                ManualCapturePageEntity(
                    pageHash = hash,
                    packageName = pkg,
                    sampleCount = next.sampleCount,
                    firstSeenAt = next.firstSeenAt,
                    lastSeenAt = next.lastSeenAt,
                    learned = next.learned,
                    autoTriggerCount = existing?.autoTriggerCount ?: 0,
                    lastAutoAt = existing?.lastAutoAt ?: 0L
                )
            )
            // 有界清理：默认保留最近 90 天出现过的页面统计
            dao.deleteStaleBefore(nowMs - STALE_RETENTION_MS)
        }
        if (saved.isFailure) {
            Timber.w(saved.exceptionOrNull(), "记录手动识屏页面失败 pkg=%s", pkg)
            return@withContext false
        }
        refreshCache()
        if (becameLearned) {
            Timber.i("页面学习完成 pkg=%s samples=%d", pkg, next.sampleCount)
        }
        becameLearned
    }

    suspend fun markAutoTriggered(pageHash: String, nowMs: Long) {
        if (pageHash.isBlank()) return
        withContext(ioDispatcher) {
            runCatching { dao.markAutoTriggered(pageHash, nowMs) }
        }
    }

    /** 无障碍服务连接 / 学习写入后刷新进程内缓存。 */
    suspend fun refreshCache() = withContext(ioDispatcher) {
        runCatching {
            ManualPageLearningCache.update(
                dao.learnedPages().map { it.pageHash to it.packageName }
            )
        }.onFailure { Timber.w(it, "刷新页面学习缓存失败") }
        Unit
    }

    private companion object {
        const val STALE_RETENTION_MS = 90L * 24L * 60L * 60L * 1000L
    }
}
