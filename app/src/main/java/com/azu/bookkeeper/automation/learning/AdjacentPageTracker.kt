package com.azu.bookkeeper.automation.learning

import com.azu.bookkeeper.automation.feedback.PageFingerprint
import java.util.concurrent.ConcurrentHashMap

/**
 * v1.5.4：进程内「当前页 + 上级页」指纹跟踪器。
 *
 * 无障碍服务每 2~3 秒轮询一次页面；用户在下一屏主动识屏时，
 * [LightweightCapture] 用 [parentHash] 拿到进入当前页之前的那一屏指纹，
 * 与当前页指纹组合成 [AdjacentPagePolicy.jointHash] 作为学习 / 联判的键。
 *
 * 每个包名独立记「上一屏 → 当前屏」，同一屏重复轮询不会覆盖上级屏。
 * 只在内存里保留，不落库、不联网；进程被杀后自然清空，parent 为空时联判退化为单页判定。
 */
object AdjacentPageTracker {

    private data class Seen(
        val currentHash: String,
        val parentHash: String,
        val atMs: Long
    )

    private val lastByPackage = ConcurrentHashMap<String, Seen>()
    private val textByHash = ConcurrentHashMap<String, String>()

    /**
     * 记录刚读到的一屏，返回「进入它之前的那一屏」指纹。
     * 超时（切后台 / 熄屏很久）视为断开，返回空串退化为单页判定。
     */
    @Synchronized
    fun observe(packageName: String, rawText: String, nowMs: Long = System.currentTimeMillis()): String {
        if (packageName.isBlank() || rawText.isBlank()) return ""
        val hash = PageFingerprint.of(packageName, rawText)
        val previous = lastByPackage[packageName]
        if (previous != null && previous.currentHash == hash) {
            return previous.parentHash.takeIfFresh(previous.atMs, nowMs)
        }
        val parent = if (previous != null) {
            previous.currentHash.takeIfFresh(previous.atMs, nowMs)
        } else ""
        lastByPackage[packageName] = Seen(hash, parent, nowMs)
        if (textByHash.size >= MAX_TEXT_CACHE) textByHash.clear()
        textByHash[hash] = rawText.take(MAX_TEXT_CHARS)
        return parent
    }

    /**
     * 只读当前页的上级指纹，不推进状态。主动识屏时用：快照已读到当前屏，
     * 这里拿的是进入它之前的那一屏；若当前屏还没被轮询记过，则登记它并返回空串。
     */
    fun parentHash(
        packageName: String,
        rawText: String,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        if (packageName.isBlank() || rawText.isBlank()) return ""
        val hash = PageFingerprint.of(packageName, rawText)
        val seen = lastByPackage[packageName]
        if (seen != null && seen.currentHash == hash) {
            return seen.parentHash.takeIfFresh(seen.atMs, nowMs)
        }
        observe(packageName, rawText, nowMs)
        return ""
    }

    /**
     * 记住「联合键 → 样本原文」。主动识屏学习成功时调用，联判时按联合键取回样本做内容行比对。
     * 只在进程内保留，不落库、不联网；进程被杀后样本丢失，联判退化为「只靠指纹 + 内容为空不否决」。
     */
    @Synchronized
    fun rememberSample(jointHash: String, rawText: String) {
        if (jointHash.isBlank() || rawText.isBlank()) return
        if (textByHash.size >= MAX_TEXT_CACHE) textByHash.clear()
        textByHash[jointHash] = rawText.take(MAX_TEXT_CHARS)
    }

    /** 取样本原文（有限长度），给 [AdjacentPagePolicy.contentMatchRatio] 用。 */
    fun sampleText(hash: String): String = textByHash[hash].orEmpty()

    @Synchronized
    fun clear() {
        lastByPackage.clear()
        textByHash.clear()
    }

    private fun String.takeIfFresh(atMs: Long, nowMs: Long): String =
        if (isNotBlank() && nowMs - atMs <= AdjacentPagePolicy.PARENT_TTL_MS) this else ""

    private const val MAX_TEXT_CACHE = 64
    private const val MAX_TEXT_CHARS = 1200
}
