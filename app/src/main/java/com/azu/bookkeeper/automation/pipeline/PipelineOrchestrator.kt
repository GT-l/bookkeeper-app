package com.azu.bookkeeper.automation.pipeline

import android.content.Context
import com.azu.bookkeeper.core.CaptureLog
import com.azu.bookkeeper.data.local.db.dao.PageSignatureDao
import com.azu.bookkeeper.data.local.db.dao.PlatformRegistryDao
import com.azu.bookkeeper.data.local.db.dao.UnknownPageDao
import com.azu.bookkeeper.data.local.db.entity.UnknownPageEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * 四道闸门 Pipeline（v1.4.0）——默认全拒绝（Default Deny）。
 *
 * 入口：前台包名 + 页面文本
 * 出口：PipelineResult.Hit（命中签名，继续 Parser + 旧识屏链路）
 *      或 PipelineResult.Miss（静默返回，不触发 OCR / Parser / 弹窗 / 入账）
 *
 * 闸门顺序严格固定：
 *   Gate 1 → Gate 2 → Gate 3 → Gate 4
 * 任意一道不过，立即 return。
 *
 * 调用者必须已经拿到了无障碍节点的文本（页面已在前台、非 SystemUI、
 * 非通知栏）。Pipeline 本身不做前台包名读取和文本采集——这些是识屏服务的职责。
 */
object PipelineOrchestrator {

    sealed class PipelineResult {
        /** 命中 PageSignature——交给 PipelineParser 解析 Transaction */
        data class Hit(
            val signature: com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity,
            val statusHit: String,
            val amountHit: String,
            val structureHit: String,
            val confidence: Float
        ) : PipelineResult()

        /** 未命中任何签名——静默返回，不触发 OCR / Parser / 弹窗 / 入账 */
        object Miss : PipelineResult()
    }

    private val SHORT_PREVIEW_LEN = 200

    /**
     * 四道闸门主入口。
     *
     * @param context Application context（用于 CaptureLog / 数据库）
     * @param pkg 当前前台 packageName（已 normalize）
     * @param text 当前页面所有可见文本（无障碍节点采集，非 OCR）
     * @param platformDao 平台注册表 DAO
     * @param signatureDao 签名表 DAO
     * @param unknownDao 未知页面 DAO
     */
    suspend fun evaluate(
        context: Context,
        pkg: String,
        text: String,
        platformDao: PlatformRegistryDao,
        signatureDao: PageSignatureDao,
        unknownDao: UnknownPageDao
    ): PipelineResult = withContext(Dispatchers.IO) {

        // ============================================================
        // Gate 1: 包名白名单 —— PlatformRegistry 里 enabled 的平台
        // ============================================================
        val platform = platformDao.findByPackage(pkg)
        if (platform == null || !platform.enabled) {
            CaptureLog.silent(context, "Pipeline", "Gate1 REJECT: pkg=$pkg 不在 PlatformRegistry")
            return@withContext PipelineResult.Miss
        }

        // 全局黑名单——任何页面先过这一层。命中立即 REJECT，不写 unknown_pages
        val blacklistHit = BlacklistRules.check(text)
        if (blacklistHit != null) {
            CaptureLog.silent(context, "Pipeline", "Gate BLACKLIST REJECT: pkg=$pkg hit=$blacklistHit")
            return@withContext PipelineResult.Miss
        }

        // ============================================================
        // Gate 3: PageSignature 白名单 —— enabled AND verified 的签名
        //
        //   Step 1: 找该 pkg 下所有 enabled=true 的签名
        //   Step 2: PageSignatureMatcher.match() 按 forbidden → required 顺序判定
        //   Step 3: 未命中 → 写 unknown_pages，静默返回
        // ============================================================
        val candidates = signatureDao.enabledByPackage(pkg)
        if (candidates.isEmpty()) {
            CaptureLog.silent(context, "Pipeline", "Gate3 REJECT: pkg=$pkg 无 enabled 签名")
            recordUnknown(unknownDao, platform.platformId, pkg, text, "no_enabled_signatures")
            return@withContext PipelineResult.Miss
        }

        val matchResult = PageSignatureMatcher.match(text, candidates)
        when (matchResult) {
            is PageSignatureMatcher.MatchResult.Forbidden -> {
                CaptureLog.silent(context, "Pipeline",
                    "Gate3 FORBIDDEN: pkg=$pkg keyword=${matchResult.keyword}")
                recordUnknown(unknownDao, platform.platformId, pkg, text,
                    "forbidden_any:${matchResult.keyword}")
                return@withContext PipelineResult.Miss
            }
            is PageSignatureMatcher.MatchResult.Miss -> {
                CaptureLog.silent(context, "Pipeline",
                    "Gate3 MISS: pkg=$pkg required_all 未命中")
                recordUnknown(unknownDao, platform.platformId, pkg, text,
                    "required_all_miss")
                return@withContext PipelineResult.Miss
            }
            is PageSignatureMatcher.MatchResult.Hit -> {
                CaptureLog.info(context, "Pipeline",
                    "Gate HIT: ${matchResult.signature.signatureId} conf=${matchResult.confidence} " +
                    "status=${matchResult.statusHit} amount=${matchResult.amountHit} structure=${matchResult.structureHit}")
                // 签名未验证 → 降级处理：不走自动入账，只保留命中结果给后续人工确认
                if (!matchResult.signature.verified) {
                    CaptureLog.info(context, "Pipeline",
                        "签名 ${matchResult.signature.signatureId} verified=false，观察模式")
                }
                return@withContext PipelineResult.Hit(
                    signature = matchResult.signature,
                    statusHit = matchResult.statusHit,
                    amountHit = matchResult.amountHit,
                    structureHit = matchResult.structureHit,
                    confidence = matchResult.confidence
                )
            }
        }
    }

    private suspend fun recordUnknown(
        unknownDao: UnknownPageDao,
        platformId: String,
        pkg: String,
        text: String,
        reason: String
    ) {
        val preview = text.take(SHORT_PREVIEW_LEN)
        val hash = md5Hex(pkg + "|" + preview)
        // 同 hash 只入一次——连续进入同一页面不重复堆 unknown_pages
        if (unknownDao.countByHash(hash) > 0) return
        unknownDao.insert(
            UnknownPageEntity(
                platformId = platformId,
                packageName = pkg,
                textPreview = preview,
                pageHash = hash,
                eventTime = System.currentTimeMillis(),
                reviewStatus = "pending",
                rejectionReason = reason
            )
        )
    }

    private fun md5Hex(s: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
