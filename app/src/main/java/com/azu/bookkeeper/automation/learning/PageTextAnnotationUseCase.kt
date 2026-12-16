package com.azu.bookkeeper.automation.learning

import com.azu.bookkeeper.BuildConfig
import com.azu.bookkeeper.automation.classify.PurposeKeywordStore
import com.azu.bookkeeper.automation.feedback.PageFingerprint
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.data.local.db.dao.PageTextAnnotationDao
import com.azu.bookkeeper.data.local.db.entity.PageTextAnnotationEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** 导出给算法侧的单页标注样本（字段含义稳定，改字段名等于破坏下游消费方）。 */
@Serializable
data class TextAnnotationSample(
    val pageHash: String,
    val packageName: String,
    val rawText: String,
    val amountLine: String,
    val purposeLine: String,
    val remarkLine: String,
    val direction: String,
    /** v1.5.3：用户选的用途标签（App 内标签名 / ID），供算法侧对齐标签体系。 */
    val purposeTagName: String = "",
    val purposeTagId: Long = 0L,
    val annotationCount: Int,
    val updatedAt: Long,
    val appVersion: String
)

/** 整个配置文件的顶层结构，带元信息便于算法侧甄别来源与版本。 */
@Serializable
data class TextAnnotationConfig(
    val schemaVersion: Int = 2,
    val exportedAt: Long,
    val appVersion: String,
    val pages: List<TextAnnotationSample>
)

/**
 * v1.5.1：页面文字逐行标注的读写与导出。
 *
 * 触发点：
 * - 主动识屏失败 / 用户点「记错了」 → 标注界面 → [save]
 * - CaptureCoordinator / LightweightCapture 抽取前 → [find] 拿到标注作为下次识别依据
 * - 设置页「导出识别标注配置」 → [exportConfigJson] → 写文件 → 系统分享
 */
@Singleton
class PageTextAnnotationUseCase @Inject constructor(
    private val dao: PageTextAnnotationDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    suspend fun find(pageHash: String): PageTextAnnotationEntity? = withContext(ioDispatcher) {
        if (pageHash.isBlank()) null else runCatching { dao.findByHash(pageHash) }.getOrNull()
    }

    suspend fun findForPage(packageName: String, rawText: String): PageTextAnnotationEntity? =
        find(PageFingerprint.of(packageName, rawText))

    /**
     * 保存用户标注。原文行必须是 [rawText] 里真实存在的一行，否则归一化为空（视为未标注）。
     * 同一页面重复标注时累加 annotationCount，保留首次时间。
     */
    suspend fun save(
        packageName: String,
        rawText: String,
        amountLine: String,
        purposeLine: String,
        remarkLine: String,
        direction: String,
        purposeTagId: Long = 0L,
        purposeTagName: String = "",
        nowMs: Long = System.currentTimeMillis(),
        /** v1.5.6：商品行（多选），不落库，只喂用途反向词库辅助识别。 */
        goodsLines: List<String> = emptyList(),
        /** v1.5.6：行号 → 字段角色，只进进程内位置先验，不写数据库。 */
        lineRoles: Map<Int, String> = emptyMap()
    ): Boolean = withContext(ioDispatcher) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || rawText.isBlank()) return@withContext false
        val normalizedAmount = TextAnnotationPolicy.normalizeLine(rawText, amountLine)
        val normalizedPurpose = TextAnnotationPolicy.normalizeLine(rawText, purposeLine)
        val normalizedRemark = TextAnnotationPolicy.normalizeLine(rawText, remarkLine)
        val normalizedDirection = TextAnnotationPolicy.normalizeDirection(direction)
        // v1.5.6：只标了用途分类 / 商品也算有效标注（新标注页「用途」单选 + 商品多选）。
        val hasPurposeCategory = purposeTagId > 0L || purposeTagName.isNotBlank()
        val hasGoods = goodsLines.any { it.isNotBlank() }
        if (!TextAnnotationPolicy.isUsable(
                normalizedAmount, normalizedPurpose, normalizedRemark, normalizedDirection
            ) && !hasPurposeCategory && !hasGoods
        ) return@withContext false

        val hash = PageFingerprint.of(pkg, rawText)
        val existing = runCatching { dao.findByHash(hash) }.getOrNull()
        val entity = PageTextAnnotationEntity(
            pageHash = hash,
            packageName = pkg,
            rawText = rawText,
            amountLine = normalizedAmount,
            purposeLine = normalizedPurpose,
            remarkLine = normalizedRemark,
            direction = normalizedDirection,
            purposeTagId = purposeTagId.coerceAtLeast(0L),
            purposeTagName = purposeTagName.trim(),
            annotationCount = (existing?.annotationCount ?: 0) + 1,
            firstSeenAt = existing?.firstSeenAt?.takeIf { it > 0L } ?: nowMs,
            updatedAt = nowMs,
            appVersion = BuildConfig.VERSION_NAME
        )
        val ok = runCatching { dao.upsert(entity) }.isSuccess
        if (!ok) Timber.w("保存页面文字标注失败 hash=%s", hash)
        if (ok) {
            // v1.5.6：位置与商品都只进进程内学习层，不写库——用户拍板「位置不存数据库」。
            // 落库失败时也不喂学习层，保证「记住的识别方式」与「位置加速」一致。
            if (lineRoles.isNotEmpty()) {
                AnnotationPositionTracker.learn(hash, TextAnnotationPolicy.splitLines(rawText), lineRoles)
            }
            if (purposeTagName.isNotBlank()) {
                // 正向把用途行的词 + 商品行的词都记到该用途名下，供下次反向命中。
                val seeds = listOf(normalizedPurpose, normalizedRemark)
                    .plus(goodsLines.map { TextAnnotationPolicy.normalizeLine(rawText, it) })
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                if (seeds.isNotBlank()) PurposeKeywordStore.learn(purposeTagName, seeds)
            }
        }
        ok
    }

    /**
     * v1.5.5：只记住「用途（分类）」，用于其他支出界面的自动分类确认 / 快速添加。
     * 保留该页面已有的金额 / 用途 / 备注 / 方向标注，只覆盖用途分类并累加标注次数；
     * 这样下次同页面识屏时 [findForPage] 能直接拿到分类，不必再走关键词猜测。
     */
    suspend fun rememberPurpose(
        packageName: String,
        rawText: String,
        categoryId: Long,
        categoryName: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = withContext(ioDispatcher) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || rawText.isBlank() || categoryId <= 0L) return@withContext false
        val hash = PageFingerprint.of(pkg, rawText)
        val existing = runCatching { dao.findByHash(hash) }.getOrNull()
        val entity = PageTextAnnotationEntity(
            pageHash = hash,
            packageName = pkg,
            rawText = rawText,
            amountLine = existing?.amountLine.orEmpty(),
            purposeLine = existing?.purposeLine.orEmpty(),
            remarkLine = existing?.remarkLine.orEmpty(),
            direction = existing?.direction.orEmpty(),
            purposeTagId = categoryId,
            purposeTagName = categoryName.trim(),
            annotationCount = (existing?.annotationCount ?: 0) + 1,
            firstSeenAt = existing?.firstSeenAt?.takeIf { it > 0L } ?: nowMs,
            updatedAt = nowMs,
            appVersion = BuildConfig.VERSION_NAME
        )
        val ok = runCatching { dao.upsert(entity) }.isSuccess
        if (!ok) Timber.w("保存用途标注失败 hash=%s", hash)
        ok
    }

    /** 导出配置文件 JSON（只含有实际标注的页面，避免空样本污染）。 */
    suspend fun exportConfigJson(nowMs: Long = System.currentTimeMillis()): String =
        withContext(ioDispatcher) {
            val pages = runCatching { dao.annotatedPages() }.getOrDefault(emptyList()).map {
                TextAnnotationSample(
                    pageHash = it.pageHash,
                    packageName = it.packageName,
                    rawText = it.rawText,
                    amountLine = it.amountLine,
                    purposeLine = it.purposeLine,
                    remarkLine = it.remarkLine,
                    direction = it.direction,
                    purposeTagName = it.purposeTagName,
                    purposeTagId = it.purposeTagId,
                    annotationCount = it.annotationCount,
                    updatedAt = it.updatedAt,
                    appVersion = it.appVersion
                )
            }
            Json { prettyPrint = true; ignoreUnknownKeys = true }.encodeToString(
                TextAnnotationConfig(
                    exportedAt = nowMs,
                    appVersion = BuildConfig.VERSION_NAME,
                    pages = pages
                )
            )
        }

    suspend fun count(): Int = withContext(ioDispatcher) {
        runCatching { dao.count() }.getOrDefault(0)
    }

    suspend fun clearAll() = withContext(ioDispatcher) {
        runCatching { dao.clearAll() }
    }
}
