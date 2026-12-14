package com.azu.bookkeeper.automation.learning

import com.azu.bookkeeper.automation.feedback.PageFingerprint
import com.azu.bookkeeper.core.md5

/**
 * v1.5.4：用户主动识屏页面的「当前页 + 上级页」联合判定（纯函数，可 JVM 单测）。
 *
 * 真机问题：同一个 App 里「当前页」指纹一直是「新订单 / 订单确认」这类通用页，
 * 上级页面 id 却稳定地区分了入口（例如从「我的订单」进 vs 从视频里进）。
 * 只看当前页会把两个完全不同语义的页面当成一个学习样本，导致错记。
 *
 * 解法：页面身份从「单页指纹」升级为「上级页指纹 + 当前页指纹」的联合键；
 * 只有当两屏指纹都和样本一致、且**大部分**内容行能对上时才启动自动判定。
 * 用户点「记错了」时，负反馈同时写进联合键，让这条流被抑制（自动调整）。
 *
 * 设计要点：
 * - 上级页缺失（冷启动 / 读不到）时退化为单页联合（parent=""），与旧行为兼容；
 * - 内容匹配用「归一化后的行集合交集 / 样本行数」，≥ [MIN_CONTENT_MATCH] 才算「大部分」；
 * - 归一化复用 [PageFingerprint.normalize]，金额 / 单号 / 日期变化不会打断匹配；
 * - 联合键劈开哈希而不是拼接明文，避免把两页原文长度信息带进配置文件。
 */
object AdjacentPagePolicy {

    /** 联判认为「大部分内容一致」的最低行匹配率。 */
    const val MIN_CONTENT_MATCH = 0.6f

    /** 一屏快照在多久内算「上一屏」，超时（如切后台再回来）不当上级页。 */
    const val PARENT_TTL_MS = 3L * 60L * 1000L

    /**
     * 联合页面键：`md5("parent|current")`。
     * parent 为空时退化为当前页指纹本身，兼容老样本与冷启动。
     */
    fun jointHash(parentHash: String, currentHash: String): String =
        if (parentHash.isBlank()) currentHash else "$parentHash|$currentHash".md5()

    /** 当前页指纹（复用统一口径，保证与反馈 / 学习表同一键空间）。 */
    fun currentHash(packageName: String, rawText: String): String =
        PageFingerprint.of(packageName, rawText)

    /**
     * 内容行匹配率：样本里归一化后的非空行，有多少比例出现在当前页。
     * 样本为空返回 1f（没有可对照内容时不因这一项否决）。
     */
    fun contentMatchRatio(sampleText: String, currentText: String): Float {
        val sampleLines = normalizedLineSet(sampleText)
        if (sampleLines.isEmpty()) return 1f
        val currentLines = normalizedLineSet(currentText)
        if (currentLines.isEmpty()) return 0f
        return sampleLines.count { it in currentLines }.toFloat() / sampleLines.size.toFloat()
    }

    /**
     * 是否启动自动判定。三项全过才启动：
     * 1. 该「上级 + 当前」组合已被学习；
     * 2. 当前页指纹与样本当前页一致（由调用方用 jointHash 命中保证，这里再挡空值）；
     * 3. 内容行匹配率达标。
     */
    fun shouldAutoStart(
        jointLearned: Boolean,
        currentHash: String,
        contentMatch: Float
    ): Boolean = jointLearned && currentHash.isNotBlank() && contentMatch >= MIN_CONTENT_MATCH

    private fun normalizedLineSet(text: String): Set<String> =
        text.lines()
            .map { PageFingerprint.normalize(it.trim()) }
            .filter { it.isNotBlank() }
            .toSet()
}
