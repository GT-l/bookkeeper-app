package com.azu.bookkeeper.automation.pipeline

import com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity
import kotlinx.serialization.json.Json

/**
 * PageSignature 匹配引擎（v1.4.0）。
 *
 * 匹配顺序严格按照用户设计文档第七章：
 *
 * Step 1：检查 forbidden_any —— 命中任一禁止条件 → REJECT，记录 rejection_reason
 * Step 2：检查 required_all 三类（status / amount / structure）——**同时**命中才放行
 * Step 3：未满足 → 记录 unknown_pages，静默返回
 *
 * 不允许模糊匹配，不允许 optional_boost 代替 required_all，不允许跨签名 fallback。
 */
object PageSignatureMatcher {

    private val json = Json { ignoreUnknownKeys = true }

    /** 单页匹配结果 */
    sealed class MatchResult {
        /** 命中 —— 返回签名 + 命中的类别数（3 = 完美命中） */
        data class Hit(
            val signature: PageSignatureEntity,
            val statusHit: String,
            val amountHit: String,
            val structureHit: String,
            val confidence: Float
        ) : MatchResult()

        /** 被 forbidden_any 禁止 */
        data class Forbidden(val keyword: String) : MatchResult()

        /** 未命中 required_all */
        object Miss : MatchResult()
    }

    /**
     * 从候选签名列表里找第一个匹配（同一个 package_name 下的候选签名依次尝试）。
     *
     * @param text 页面文本（已清洗，含无障碍节点所有可见文字）
     * @param signatures 该包名下 enabled=true 的候选签名列表
     */
    fun match(text: String, signatures: List<PageSignatureEntity>): MatchResult {
        if (text.isBlank() || signatures.isEmpty()) return MatchResult.Miss

        for (sig in signatures) {
            // Step 1: forbidden_any —— 命中任一禁止条件即 REJECT
            val forbiddenList = parseJsonArray(sig.forbiddenAnyJson)
            val forbiddenHit = forbiddenList.firstOrNull { text.contains(it) }
            if (forbiddenHit != null) {
                return MatchResult.Forbidden(forbiddenHit)
            }

            // Step 2: required_all —— status / amount / structure 三类必须同时命中
            val statusList = parseJsonArray(sig.requiredStatusJson)
            val amountList = parseJsonArray(sig.requiredAmountJson)
            val structureList = parseJsonArray(sig.requiredStructureJson)

            val statusHit = statusList.firstOrNull { text.contains(it) }
            val amountHit = amountList.firstOrNull { text.contains(it) }
            val structureHit = structureList.firstOrNull { text.contains(it) }

            if (statusHit != null && amountHit != null && structureHit != null) {
                // confidence = 命中类别数 / 3 * 基础置信度 + optional_boost 加成
                val optionalBoost = parseJsonArray(sig.optionalBoostJson)
                val boostCount = optionalBoost.count { text.contains(it) }
                val baseConfidence = 0.75f
                val boostBonus = (boostCount * 0.03f).coerceAtMost(0.15f)
                val confidence = (baseConfidence + boostBonus).coerceAtMost(0.98f)
                return MatchResult.Hit(sig, statusHit, amountHit, structureHit, confidence)
            }

            // Step 3: 未满足 required_all —— 尝试下一个签名
        }

        return MatchResult.Miss
    }

    private fun parseJsonArray(jsonStr: String): List<String> = runCatching {
        json.decodeFromString<List<String>>(jsonStr)
    }.getOrDefault(emptyList())
}
