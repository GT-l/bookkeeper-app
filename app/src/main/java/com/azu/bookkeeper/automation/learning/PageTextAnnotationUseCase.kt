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
        find(PageFingerprint.of(packageName.trim().ifEmpty { ANONYMOUS_PACKAGE }, rawText))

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
        // v1.5.8：截图 OCR 兜底路径拿不到来源包名（pagePackage 为空），旧逻辑直接 return false
        // → 用户标了半天却提示「保存失败」。页面指纹本就以 rawText 为主，包名只作前缀，
        // 这里用固定哨兵值兜底，保证纯 OCR 页面也能标注落库、下次同页能命中。
        val pkg = packageName.trim().ifEmpty { ANONYMOUS_PACKAGE }
        if (rawText.isBlank()) return@withContext false
        val normalizedAmount = TextAnnotationPolicy.normalizeLine(rawText, amountLine)
        val normalizedPurpose = TextAnnotationPolicy.normalizeLine(rawText, purposeLine)
        // v1.5.7：备注 / 商品是多选拼接串，必须逐段归一化，否则整串不在原文里会被判空、
        // 导致「标了却没落库、重启全丢」。商品行并入 remark_line 一起持久化
        // （下游只有编辑页回填备注一处，商品与备注在账单里本就同属 remark 文字，语义一致）。
        val normalizedRemark = TextAnnotationPolicy.normalizeLineList(
            rawText,
            listOf(remarkLine).plus(goodsLines).filter { it.isNotBlank() }
                .joinToString(TextAnnotationPolicy.JOIN_SEP)
        )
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
        // v1.5.8：与 save 同口径，纯 OCR 页面无包名也能记住用途
        val pkg = packageName.trim().ifEmpty { ANONYMOUS_PACKAGE }
        if (rawText.isBlank() || categoryId <= 0L) return@withContext false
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

    /**
     * v1.5.7：冷启动后从已落库标注**重建运行时学习缓存**。
     *
     * 为什么必须重建：位置和反向词库是进程内内存（用户拍板不写数据库、不上传），若不重建，
     * 每次重启都从零开始，就不是「逐渐优化」。而落库的标注文字本身就是学习成果的持久载体——
     * - 位置：`amount_line` / `purpose_line` / `remark_line` 在 `raw_text` 里的行号，用 indexOf 推导，
     *   不新增任何数据库列（严格符合「位置不存数据库」）；
     * - 用途词：`purpose_line`（用途文字行）+ `remark_line`（备注/商品行）+ `purpose_tag_name`（分类），
     *   天然是「用户标注过的词 ↔ 用途」训练对，重建反向词库。
     *
     * 重建是「尽力而为」：单页推导失败不影响其它页，读库异常整体静默。
     * @return 成功重建的页面数（启动日志 / 自检用）。
     */
    suspend fun rebuildRuntimeCache(): Int = withContext(ioDispatcher) {
        val pages = runCatching { dao.annotatedPages() }.getOrDefault(emptyList())
        var restored = 0
        for (page in pages) {
            runCatching {
                val lines = TextAnnotationPolicy.splitLines(page.rawText)
                if (lines.isEmpty()) return@runCatching
                val hash = if (page.pageHash.isNotBlank()) {
                    page.pageHash
                } else {
                    PageFingerprint.of(page.packageName, page.rawText)
                }
                val roles = restoreLineRoles(lines, page.amountLine, page.purposeLine, page.remarkLine)
                if (roles.isNotEmpty()) AnnotationPositionTracker.learn(hash, lines, roles)
                if (page.purposeTagName.isNotBlank()) {
                    val words = listOf(page.purposeLine, page.remarkLine)
                        .flatMap { TextAnnotationPolicy.normalizeLineList(page.rawText, it).split(TextAnnotationPolicy.JOIN_SEP) }
                        .plus(page.purposeTagName)
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                    if (words.isNotBlank()) PurposeKeywordStore.learn(page.purposeTagName, words)
                }
                restored++
            }
        }
        restored
    }

    companion object {
        /** 截图 OCR 无来源包名时的固定前缀：与 findForPage 共用，保证写入/查询同一口径。 */
        const val ANONYMOUS_PACKAGE = "ocr_unknown_package"

        /**
         * 从落库的标注文字反推「行号 → 角色」。纯函数，供 JVM 单测。
         * 每行只在原文里精确匹配，匹配不到就跳过（页面改版后旧行不再出现，属正常失效）。
         */
        fun restoreLineRoles(
            lines: List<String>, amountLine: String, purposeLine: String, remarkLine: String
        ): Map<Int, String> {
            val roles = mutableMapOf<Int, String>()
            // 必须用 isNotBlank 守卫：indexOf("") = 0 会把第一行误标成金额/用途。
            if (amountLine.isNotBlank()) {
                lines.indexOf(amountLine.trim()).takeIf { it >= 0 }
                    ?.let { roles[it] = AnnotationPositionTracker.ROLE_AMOUNT }
            }
            if (purposeLine.isNotBlank()) {
                lines.indexOf(purposeLine.trim()).takeIf { it >= 0 }
                    ?.let { roles[it] = AnnotationPositionTracker.ROLE_PURPOSE }
            }
            remarkLine.split(TextAnnotationPolicy.JOIN_SEP).map { it.trim() }.filter { it.isNotEmpty() }
                .forEach { text -> lines.indexOf(text).takeIf { it >= 0 }?.let { roles[it] = AnnotationPositionTracker.ROLE_REMARK } }
            return roles
        }
    }

    suspend fun count(): Int = withContext(ioDispatcher) {
        runCatching { dao.count() }.getOrDefault(0)
    }

    suspend fun clearAll() = withContext(ioDispatcher) {
        runCatching { dao.clearAll() }
    }
}
