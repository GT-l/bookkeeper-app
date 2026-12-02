package com.azu.bookkeeper.automation.feedback

/**
 * v1.4.2 核心算法：基于用户纠错的页面级自适应处置策略（纯函数 object + 不可变 data class）。
 *
 * 【完整设计说明：为什么这样设计】
 *
 * 1. 为什么用滑动窗口而不是累计总数：
 *    识别质量不是常量——换手机、换 ROM、换支付场景、OCR 升级都会让同一个页面的表现漂移。
 *    若用「历史累计误报率」，早期犯过的错会被永久记住，后来已经变好的页面再也翻不了身；
 *    反过来，新页面刚开始误报也会被大量历史正确样本稀释，迟迟得不到处置。
 *    因此处置只看最近 WINDOW_SIZE=20 条的滑动窗口，跟随「最近的识别质量」；recent 有界，
 *    不会随使用时长无限增长。累计字段 total/wrong 仅用于统计与持久化，不参与判定。
 *
 * 2. 为什么分层处置（NONE / REQUIRE_CONFIRM / SUPPRESS 三级）：
 *    一刀切必然两难：全部自动入账会错记，稍有可疑就拒绝会漏记。
 *    分层后，轻度可疑（误报率 ≥ 0.3）只要求人工确认，不阻断记账；
 *    高度可疑（误报率 ≥ 0.6 或末尾连续 3 次误报）才硬抑制、不自动入账。
 *    用户只为少数可疑页面多按一次确认，而不是为所有页面买单。
 *
 * 3. 为什么可恢复：
 *    一次错就永久拉黑会漏记——页面会改版、商户会换模板、用户场景会变。
 *    所以抑制有明确期限（SUPPRESS_MS = 7 天），到期进入观察期：
 *    最近 3 次全为正确就清掉抑制并归零重新学习；仍有误报则重新抑制。
 *    30 天没有任何事件则统计清零（隐私 + 有界）；时钟回拨按「刚发生过」处理，不产生负数。
 *
 * 4. 依据是什么：
 *    - 用户纠错（点「记错了」/删除误记）是最干净的负反馈标注：来自真实用户、与具体页面一一对应
 *      （键由 [PageFingerprint] 给出），无需人工打标，也不存在「模型自己判自己」的循环依赖。
 *    - 单一全局阈值会漂移：不同页面、不同 ROM、不同 OCR 版本的质量分布不同，全局阈值必然误伤。
 *    - 一次错就永久拉黑会漏记：必须给页面改版后的自愈机会。
 *    → 因此形成「按页面指纹 + 滑动窗口 + 分层处置 + 到期可恢复」的闭环。
 *
 * 【纯函数约定】
 * 所有方法都不修改入参、不读时钟、不访问磁盘；时间一律由调用方以 nowMs 显式传入。
 * [evaluate] 只做判断，不做状态迁移；抑制截止的设置 / 清除、窗口的收敛全部在 [update] 完成，
 * 这样同一组输入永远得到同一组输出，便于单测、DAO 聚合（[fold]）与模块级闭环测试。
 */
object FeedbackAdaptionPolicy {

    const val WINDOW_SIZE: Int = 20
    const val MIN_SAMPLES: Int = 3
    const val WRONG_RATE_THRESHOLD: Float = 0.6f
    const val CONFIRM_RATE_THRESHOLD: Float = 0.3f
    const val RECENT_WRONG_STREAK: Int = 3
    const val SUPPRESS_MS: Long = 7L * 24 * 3600_000L
    const val STALE_MS: Long = 30L * 24 * 3600_000L

    enum class Action { NONE, REQUIRE_CONFIRM, SUPPRESS }

    data class FeedbackRecord(val pageHash: String, val wrong: Boolean, val timeMs: Long)

    data class PageStats(
        val total: Int = 0,
        val wrong: Int = 0,
        val recent: List<Boolean> = emptyList(),
        val lastWrongAtMs: Long = 0L,
        val suppressedUntilMs: Long = 0L,
        val lastEventAtMs: Long = 0L
    )

    /**
     * 折叠一条反馈，返回新的不可变统计。
     *
     * 判定优先级：硬抑制期间仍照常记录样本（末尾连续 3 次误报会按规则 2 续期）；
     * 抑制到期则进入观察期——最近 3 次全对就归零重新学习，仍有误报就重新抑制；
     * 未抑制时按「末尾连续误报」与「窗口误报率」决定是否设置抑制截止。
     */
    fun update(stats: PageStats, wrong: Boolean, nowMs: Long): PageStats {
        val nextRecent = (stats.recent + wrong).takeLast(WINDOW_SIZE)
        val size = nextRecent.size
        val wrongInWindow = nextRecent.count { it }
        val rate = if (size == 0) 0f else wrongInWindow.toFloat() / size.toFloat()
        val enough = size >= MIN_SAMPLES
        val tail = nextRecent.takeLast(RECENT_WRONG_STREAK)
        val trailingWrong = size >= RECENT_WRONG_STREAK && tail.all { it }
        val trailingCorrect = size >= RECENT_WRONG_STREAK && tail.all { !it }

        var suppression = stats.suppressedUntilMs
        val expired = stats.suppressedUntilMs > 0L && stats.suppressedUntilMs <= nowMs
        if (expired) {
            // 观察期：以最近 3 次为准，旧的误报不再一票否决。
            if (trailingCorrect) {
                // 归零重新学习：清掉抑制，同时清掉被污染的历史窗口。
                return PageStats()
            }
            if (wrong || (enough && rate >= WRONG_RATE_THRESHOLD)) {
                suppression = nowMs + SUPPRESS_MS
            }
            // 其余情况保留已到期的截止值，继续观察，不提前下结论。
        } else if (trailingWrong || (enough && rate >= WRONG_RATE_THRESHOLD)) {
            suppression = nowMs + SUPPRESS_MS
        }

        return PageStats(
            total = stats.total + 1,
            wrong = stats.wrong + (if (wrong) 1 else 0),
            recent = nextRecent,
            lastWrongAtMs = if (wrong) nowMs else stats.lastWrongAtMs,
            suppressedUntilMs = suppression,
            lastEventAtMs = nowMs
        )
    }

    /**
     * 当前应如何处置：纯判断，不修改 [stats]。
     *
     * 优先级：硬抑制 → 末尾连续 3 次误报 → 窗口误报率 ≥ 0.6 → ≥ 0.3 → NONE。
     */
    fun evaluate(stats: PageStats, nowMs: Long): Action {
        if (stats.suppressedUntilMs > nowMs) return Action.SUPPRESS
        val size = stats.recent.size
        if (size >= RECENT_WRONG_STREAK && stats.recent.takeLast(RECENT_WRONG_STREAK).all { it }) {
            return Action.SUPPRESS
        }
        if (size >= MIN_SAMPLES) {
            val rate = stats.recent.count { it }.toFloat() / size.toFloat()
            if (rate >= WRONG_RATE_THRESHOLD) return Action.SUPPRESS
            if (rate >= CONFIRM_RATE_THRESHOLD) return Action.REQUIRE_CONFIRM
        }
        return Action.NONE
    }

    /**
     * 置信度惩罚：误报率越高惩罚越大，严格落在 [0f, 0.3f]。
     * 样本不足 MIN_SAMPLES 时返回 0f，避免「一条误报就扣满」的抖动。
     */
    fun confidencePenalty(stats: PageStats): Float {
        val size = stats.recent.size
        if (size < MIN_SAMPLES) return 0f
        val rate = stats.recent.count { it }.toFloat() / size.toFloat()
        return (rate * 0.3f).coerceIn(0f, 0.3f)
    }

    /**
     * 过期清理：距离最后一次事件达到 STALE_MS（30 天）就清零统计（隐私 + 有界）。
     * 时钟回拨（nowMs < lastEventAtMs）按「刚发生过」处理，不产生负时间差。
     */
    fun expire(stats: PageStats, nowMs: Long): PageStats {
        val elapsed = if (nowMs < stats.lastEventAtMs) 0L else nowMs - stats.lastEventAtMs
        return if (elapsed >= STALE_MS) PageStats() else stats
    }

    /**
     * 按 pageHash 分组，把记录按 timeMs 升序折叠成 PageStats（DAO 结果聚合 / 模块测试用）。
     *
     * @param nowMs 调用方当前时间，保留在签名中供统一调用；折叠严格以 record.timeMs 为事件时间，
     *              不在这里做 expire，避免把历史样本无声抹掉，保证纯函数与结果可重现。
     */
    @Suppress("UNUSED_PARAMETER")
    fun fold(records: List<FeedbackRecord>, nowMs: Long): Map<String, PageStats> {
        val result = LinkedHashMap<String, PageStats>()
        records.sortedBy { it.timeMs }.forEach { record ->
            val prev = result[record.pageHash] ?: PageStats()
            result[record.pageHash] = update(prev, record.wrong, record.timeMs)
        }
        return result
    }
}
