package com.azu.bookkeeper.automation.capture

/**
 * D4：截图帧与「提交时现场」的一致性校验（纯函数，无副作用）。
 *
 * 背景：截图发生在 A 时刻，OCR / 解析 / 提交发生在之后的 B 时刻。期间用户可能
 * 切到别的应用、会话被换掉、场景状态推进到冷却。若仍把旧帧的识别结果写进账，
 * 就会把别的页面的文字算成当前支付结果——违反「宁可漏记不可错记 / 不猜金额」。
 * 因此提交前必须拿当前前台包名、会话 id、状态与截图时打下的戳比对，
 * 任一不符就**整帧丢弃**，不做金额补救、不做模糊匹配。
 *
 * 唯一允许的推进是 CAPTURING → COOLDOWN：CAPTURING 帧提交成功后状态机正常进入
 * 冷却，这是同一笔支付的合法时序，不能当成跨场景污染。
 *
 * 本对象不读全局状态、不写账、不使用正则；[discardReason] 只返回固定枚举文本，
 * 不含包名 / 会话 id 等任何敏感内容，可直接写日志。
 */

/** 截图瞬间打下的现场戳，不可变。 */
data class CaptureStamp(
    val capturedAtMs: Long,
    val foregroundPackage: String,
    val sessionId: String,
    val state: String
)

object OcrFrameConsistency {

    /** 兼容 `OcrFrameConsistency.CaptureStamp(...)` 的调用写法。 */
    typealias CaptureStamp = com.azu.bookkeeper.automation.capture.CaptureStamp

    /** 默认新鲜度上限：超过 5 秒的帧不再作为提交依据。 */
    const val DEFAULT_MAX_AGE_MS = 5_000L

    const val REASON_OK = "OK"
    const val REASON_PACKAGE_CHANGED = "PACKAGE_CHANGED"
    const val REASON_SESSION_CHANGED = "SESSION_CHANGED"
    const val REASON_STATE_INVALID = "STATE_INVALID"
    const val REASON_STALE = "STALE"

    private const val STATE_CAPTURING = "CAPTURING"
    private const val STATE_COOLDOWN = "COOLDOWN"

    /**
     * 整帧是否可用：现场身份一致、状态一致（或合法推进）、且未超过 [maxAgeMs]。
     * 任一条件不满足即返回 false，调用方应丢弃整帧而不是只丢某个字段。
     */
    fun matches(
        stamp: CaptureStamp,
        currentPackage: String,
        currentSessionId: String,
        currentState: String,
        nowMs: Long,
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS
    ): Boolean = identityReason(stamp, currentPackage, currentSessionId, currentState) == REASON_OK &&
        isFresh(stamp.capturedAtMs, nowMs, maxAgeMs)

    /**
     * 丢弃原因，返回值只会是 OK / PACKAGE_CHANGED / SESSION_CHANGED / STATE_INVALID / STALE。
     * 检查顺序固定为「包名 → 会话 → 状态 → 新鲜度」，与 [matches] 完全同构。
     * 不拼接任何包名、会话 id 或页面文本，避免敏感信息进入日志。
     */
    fun discardReason(
        stamp: CaptureStamp,
        currentPackage: String,
        currentSessionId: String,
        currentState: String,
        nowMs: Long
    ): String {
        val reason = identityReason(stamp, currentPackage, currentSessionId, currentState)
        if (reason != REASON_OK) return reason
        return if (isFresh(stamp.capturedAtMs, nowMs, DEFAULT_MAX_AGE_MS)) REASON_OK else REASON_STALE
    }

    private fun identityReason(
        stamp: CaptureStamp,
        currentPackage: String,
        currentSessionId: String,
        currentState: String
    ): String {
        if (stamp.foregroundPackage != currentPackage) return REASON_PACKAGE_CHANGED
        if (stamp.sessionId != currentSessionId) return REASON_SESSION_CHANGED
        if (!stateCompatible(stamp.state, currentState)) return REASON_STATE_INVALID
        return REASON_OK
    }

    /** 状态必须相同；唯一例外是采集成功后推进到冷却。反向推进一律拒绝。 */
    private fun stateCompatible(capturedState: String, currentState: String): Boolean =
        capturedState == currentState ||
            (capturedState == STATE_CAPTURING && currentState == STATE_COOLDOWN)

    /** 负年龄（时钟倒退）一律视为陈旧，宁可漏记。 */
    private fun isFresh(capturedAtMs: Long, nowMs: Long, maxAgeMs: Long): Boolean {
        if (maxAgeMs < 0L) return false
        val age = nowMs - capturedAtMs
        return age >= 0L && age <= maxAgeMs
    }
}
