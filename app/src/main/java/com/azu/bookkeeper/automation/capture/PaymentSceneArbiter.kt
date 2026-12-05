package com.azu.bookkeeper.automation.capture

/**
 * D1：支付场景仲裁器——纯函数状态机（IDLE / ARMED / CAPTURING / COOLDOWN）。
 *
 * 这个文件回答的唯一问题是「现在值不值得把一屏当作支付现场去采集」，**不判定金额、
 * 不产生账单候选、不自动记账**。记账铁律「宁可漏记不可错记 / 单证据绝不自动记账 /
 * 不猜金额」在此体现为：只有稳定的、可复核的支付现场才能把状态推到 CAPTURING，
 * 而 CAPTURING 仍需 D3 的后续判定与提交动作，本状态机自己从不写账。
 *
 * ## 为什么广告页的「限时秒杀 / 立即支付」不能触发
 * 「立即支付 / 待支付 / 收银台」是 [PaymentScreenRecognizer] 的 ENTRY 付款界面文案，
 * 「限时秒杀」是营销文案；它们都**不是支付凭据**。真凭据只能是 [PaymentEvidence] 里
 * 那组已成交字段（支付成功 / 交易单号 / 实付 / 当前状态 / 商户全称…）。
 * 因此调用方必须用 [PaymentEvidence.hasEvidence] 来填 [Event.FRAME.hasPaymentEvidence]：
 * 广告页该字段为 false，本状态机在 IDLE 收到 false 帧一律保持 IDLE，
 * 绝不会因为页面上出现「立即支付」四个字就武装或捕获。
 *
 * ## 为什么游戏弹窗（非白名单）不能触发
 * 游戏 / 短视频弹窗里也会出现「支付成功」「¥30.00」这类诱导文案或充值弹窗，
 * 但它们不在支付应用白名单（[PaymentScreenRecognizer.isPaymentPackage]，
 * 即 Constants.PAYMENT_PACKAGES）中。白名单是入口硬闸：IDLE 下非白名单包名的帧
 * 一律保持 IDLE；任何状态下 PACKAGE_LEFT 都立即回 IDLE，防止跨应用串场景。
 *
 * ## 为什么「订单 + 金额」不等于支付成功
 * 订单列表页、收银台、待支付页同样有订单号和金额，但钱还没真正付出。
 * [PaymentEvidence.evidenceKinds] 会把它们归为 ORDER_ID / AMOUNT 两类，**不归 SUCCESS_WORD**；
 * 只有完成态词（或通知 / 用户触发）才提供升级起点。状态机本身只认布尔凭据，
 * 不把「有订单号 + 有金额」当成支付成功，更不会据此猜金额。
 *
 * ## 为什么要两帧证据
 * 单帧可能来自：一闪而过的 toast、通知栏下拉遮罩、上一个窗口的残影、截图时的过渡动画。
 * 真支付结果页是稳定全屏 Activity，连续两帧（同包名、同 sessionId、间隔 ≥ 800ms）
 * 都有凭据才能从 ARMED 升到 CAPTURING——这正是「单证据绝不自动记账」在时序上的落地。
 * 累计由纯函数 [EvidenceCounter.onFrame] 完成，不持有可变状态；计数器到 2 即封顶。
 *
 * ## 为什么 IDLE 禁止 OCR / 全树收集
 * IDLE 表示「没有支付白名单、没有凭据、没有用户意图」。此时若每帧都跑 OCR 或遍历
 * 整个无障碍树：一是把广告 / 游戏弹窗的文字变成候选，制造脏账；二是持续唤醒 OCR
 * 与全树遍历，耗电、卡顿且日志噪声大。故约定：调用方只在 ARMED / CAPTURING 才允许
 * 有界重读与截图 OCR；IDLE 只做极轻量的包名与凭据布尔判断。本对象不调用 OCR，
 * 这是给调用方的契约。
 *
 * ## 纯函数与可测性
 * - [next] / [reduce] 不读取任何全局可变状态，输入相同则输出相同；
 * - [SceneMemory] 是不可变记忆载体（证据快照 + 武装时刻 + 冷却截止），
 *   由调用方在帧之间显式传递；[reduce] 同时返回新状态与新记忆，便于驱动与断言；
 * - [EvidenceCounter] 只做帧累计，返回新的 [EvidenceSnapshot]，从不修改传入快照。
 */
object PaymentSceneArbiter {

    /** 状态：冷态 → 已武装 → 采集中 → 冷却。 */
    enum class SceneState { IDLE, ARMED, CAPTURING, COOLDOWN }

    /** 一帧可观测事实。hasPaymentEvidence 必须由 [PaymentEvidence.hasEvidence] 给出。 */
    data class Frame(
        val packageName: String,
        val hasPaymentEvidence: Boolean,
        val timestampMs: Long,
        val sessionId: String
    )

    /** 全部输入事件。用大写类型名对齐设计文档里的事件名；均为不可变 data/object。 */
    sealed class Event {
        /** 支付通知到达。timestampMs 是通知自身时间，超过 90s 视为陈旧，不允许武装。 */
        data class NOTIFICATION_ARRIVED(val timestampMs: Long, val id: String) : Event()

        /** 前台切到某个包名；单独出现不携带证据，不能武装。 */
        data class PAYMENT_PACKAGE_SEEN(val packageName: String) : Event()

        /** 一帧读屏结果。 */
        data class FRAME(
            val packageName: String,
            val hasPaymentEvidence: Boolean,
            val timestampMs: Long,
            val sessionId: String
        ) : Event()

        /** 用户主动触发（手势 / 悬浮球 / 通知点击），任何灵敏度都允许武装。 */
        object USER_TRIGGERED : Event()

        /** 提交记账；仅 CAPTURING 接受，进入 COOLDOWN。 */
        object SUBMITTED : Event()

        /** 连续无证据帧数；CAPTURING 下达到 2 退回 ARMED。 */
        data class NO_EVIDENCE_FRAMES(val count: Int) : Event()

        /** 会话失效（会话 id 轮换 / 应用重启），立即回 IDLE。 */
        object SESSION_EXPIRED : Event()

        /** 用户取消，立即回 IDLE。 */
        object USER_CANCELLED : Event()

        /** 离开支付包名（切到游戏 / 桌面 / 其它应用），立即回 IDLE。 */
        object PACKAGE_LEFT : Event()

        /** 时钟推进。nowMs 参数是权威时钟，这里的 nowMs 仅作事件载荷。 */
        data class TICK(val nowMs: Long) : Event()
    }

    /** 灵敏度。STRICT 只认通知/用户主动升级；LOOSE 允许白名单单帧直接捕获。 */
    enum class Sensitivity { STRICT, BALANCED, LOOSE }

    const val COOLDOWN_MS = 10_000L
    const val ARMED_TIMEOUT_MS = 120_000L
    const val MIN_FRAME_GAP_MS = 800L

    /** 通知新鲜度上限：超过 90s 的通知不能用来武装。 */
    const val NOTIFICATION_FRESH_MS = 90_000L

    /** 证据累计快照（不可变）。字段含义见构造参数名。 */
    data class EvidenceSnapshot(
        val consecutiveEvidenceFrames: Int = 0,
        val firstEvidenceAtMs: Long = 0L,
        val lastPackage: String = "",
        val lastSessionId: String = ""
    )

    /**
     * 状态机记忆载体（不可变）。
     *
     * 为什么需要它：[next] 的签名只有 state / event / nowMs，无法记住「上一帧时间」
     * 与「冷却截止时间」；没有记忆就无法实现两帧累计、120s 超时、10s 冷却。
     * 这里把记忆显式做成参数，函数仍是纯函数，且默认值让单次调用无需关心它。
     */
    data class SceneMemory(
        val evidence: EvidenceSnapshot = EvidenceSnapshot(),
        val armedAtMs: Long = 0L,
        val lastEvidenceAtMs: Long = 0L,
        val cooldownUntilMs: Long = 0L
    ) {
        companion object {
            val EMPTY: SceneMemory = SceneMemory()
        }
    }

    /** 一次归约的结果：新状态 + 新记忆。 */
    data class Transition(val state: SceneState, val memory: SceneMemory)

    /**
     * 独立证据计数器（纯函数，不持有可变状态，每次返回新快照）。
     *
     * 只有「有证据 + 同包名 + 同 sessionId + 距第一帧 ≥ 800ms」才把计数推到 2；
     * 任一条件不满足就重新从 1 开始，绝不会因为换包 / 换会话 / 间隔太短而误累计。
     */
    object EvidenceCounter {
        fun onFrame(previous: EvidenceSnapshot, frame: Frame): EvidenceSnapshot {
            if (!frame.hasPaymentEvidence) return EvidenceSnapshot()

            val samePackage = previous.lastPackage.isNotBlank() &&
                previous.lastPackage == frame.packageName
            val sameSession = previous.lastSessionId.isNotBlank() &&
                previous.lastSessionId == frame.sessionId
            val gapOk = frame.timestampMs - previous.firstEvidenceAtMs >= MIN_FRAME_GAP_MS

            return when {
                // v1.4.8（S-03）：保持 2 的分支同步刷新时间基准。
                // 旧实现只更新包名 / 会话，firstEvidenceAtMs 越来越旧，gapOk 恒为 true，
                // 长时间会话里「两帧间隔 ≥800ms」的约束会失效。
                previous.consecutiveEvidenceFrames >= 2 && samePackage && sameSession ->
                    previous.copy(
                        firstEvidenceAtMs = frame.timestampMs,
                        lastPackage = frame.packageName,
                        lastSessionId = frame.sessionId
                    )

                previous.consecutiveEvidenceFrames == 1 && samePackage && sameSession && gapOk ->
                    previous.copy(
                        consecutiveEvidenceFrames = 2,
                        lastPackage = frame.packageName,
                        lastSessionId = frame.sessionId
                    )

                else -> EvidenceSnapshot(
                    consecutiveEvidenceFrames = 1,
                    firstEvidenceAtMs = frame.timestampMs,
                    lastPackage = frame.packageName,
                    lastSessionId = frame.sessionId
                )
            }
        }
    }

    /**
     * 纯函数状态转移（只看状态，不返回记忆）。
     *
     * 单次调用用默认 memory 即可；需要跨帧累计 / 冷却 / 超时时，调用方把上一轮
     * [reduce] 得到的 memory 传进来，或用 [reduce] 同时拿状态与记忆。
     */
    fun next(
        state: SceneState,
        event: Event,
        nowMs: Long,
        sensitivity: Sensitivity = Sensitivity.BALANCED,
        memory: SceneMemory = SceneMemory.EMPTY
    ): SceneState = reduce(state, memory, event, nowMs, sensitivity).state

    /**
     * 纯函数归约核心：给定当前状态、记忆、事件与当前时间，返回 (新状态, 新记忆)。
     * 无 I/O、无全局可变状态、无副作用。
     */
    fun reduce(
        state: SceneState,
        memory: SceneMemory,
        event: Event,
        nowMs: Long,
        sensitivity: Sensitivity = Sensitivity.BALANCED
    ): Transition {
        // 硬否定优先：任何状态离开支付现场 / 用户放弃 / 会话失效都直接冷态。
        when (event) {
            Event.USER_CANCELLED, Event.PACKAGE_LEFT, Event.SESSION_EXPIRED ->
                return Transition(SceneState.IDLE, SceneMemory.EMPTY)
            Event.SUBMITTED -> {
                if (state != SceneState.CAPTURING) return Transition(state, memory)
                return Transition(
                    SceneState.COOLDOWN,
                    SceneMemory(cooldownUntilMs = nowMs + COOLDOWN_MS)
                )
            }
            else -> Unit
        }

        return when (state) {
            SceneState.IDLE -> reduceIdle(memory, event, nowMs, sensitivity)
            SceneState.ARMED -> reduceArmed(memory, event, nowMs)
            SceneState.CAPTURING -> reduceCapturing(memory, event, nowMs)
            SceneState.COOLDOWN -> reduceCooldown(memory, nowMs)
        }
    }

    private fun reduceIdle(
        memory: SceneMemory,
        event: Event,
        nowMs: Long,
        sensitivity: Sensitivity
    ): Transition = when (event) {
        is Event.NOTIFICATION_ARRIVED -> {
            val age = nowMs - event.timestampMs
            if (event.timestampMs <= nowMs && age in 0..NOTIFICATION_FRESH_MS) {
                arm(nowMs)
            } else {
                Transition(SceneState.IDLE, SceneMemory.EMPTY)
            }
        }

        Event.USER_TRIGGERED -> arm(nowMs)

        is Event.FRAME -> {
            // 白名单 + 证据是入口硬闸；「立即支付 / 限时秒杀」按约定 hasEvidence=false。
            if (!PaymentScreenRecognizer.isPaymentPackage(event.packageName) ||
                !event.hasPaymentEvidence
            ) {
                Transition(SceneState.IDLE, SceneMemory.EMPTY)
            } else {
                when (sensitivity) {
                    // 页面证据不能主动升级：STRICT 只接受通知 / 用户触发从 IDLE 武装。
                    Sensitivity.STRICT -> Transition(SceneState.IDLE, SceneMemory.EMPTY)
                    // LOOSE 仍需白名单，但允许单帧直接捕获。
                    Sensitivity.LOOSE -> Transition(
                        SceneState.CAPTURING,
                        SceneMemory(
                            evidence = EvidenceCounter.onFrame(EvidenceSnapshot(), event.toFrame()),
                            armedAtMs = nowMs,
                            lastEvidenceAtMs = event.timestampMs
                        )
                    )
                    Sensitivity.BALANCED -> arm(nowMs, event.toFrame())
                }
            }
        }

        else -> Transition(SceneState.IDLE, memory)
    }

    private fun reduceArmed(
        memory: SceneMemory,
        event: Event,
        nowMs: Long
    ): Transition = when (event) {
        is Event.FRAME -> {
            if (!PaymentScreenRecognizer.isPaymentPackage(event.packageName)) {
                // 前台已经不是支付应用，场景作废。
                Transition(SceneState.IDLE, SceneMemory.EMPTY)
            } else if (!event.hasPaymentEvidence) {
                // 无证据帧不动状态，也不把已累计的证据加 1。
                Transition(SceneState.ARMED, memory)
            } else {
                val updated = EvidenceCounter.onFrame(memory.evidence, event.toFrame())
                val nextMemory = memory.copy(
                    evidence = updated,
                    lastEvidenceAtMs = event.timestampMs
                )
                if (updated.consecutiveEvidenceFrames >= 2) {
                    Transition(SceneState.CAPTURING, nextMemory)
                } else {
                    Transition(SceneState.ARMED, nextMemory)
                }
            }
        }

        is Event.NO_EVIDENCE_FRAMES -> Transition(SceneState.ARMED, memory)

        is Event.TICK -> {
            val baseline = maxOf(memory.armedAtMs, memory.lastEvidenceAtMs)
            // baseline<=0 表示调用方没有传武装记忆，不据此判定超时（避免 epoch 毫秒误杀）。
            if (baseline > 0L && nowMs - baseline >= ARMED_TIMEOUT_MS) {
                Transition(SceneState.IDLE, SceneMemory.EMPTY)
            } else {
                Transition(SceneState.ARMED, memory)
            }
        }

        else -> Transition(SceneState.ARMED, memory)
    }

    private fun reduceCapturing(
        memory: SceneMemory,
        event: Event,
        nowMs: Long
    ): Transition = when (event) {
        is Event.NO_EVIDENCE_FRAMES -> {
            if (event.count >= 2) rearm(nowMs) else Transition(SceneState.CAPTURING, memory)
        }

        is Event.FRAME -> {
            if (!PaymentScreenRecognizer.isPaymentPackage(event.packageName)) {
                Transition(SceneState.IDLE, SceneMemory.EMPTY)
            } else {
                Transition(
                    SceneState.CAPTURING,
                    memory.copy(
                        evidence = if (event.hasPaymentEvidence) {
                            EvidenceCounter.onFrame(memory.evidence, event.toFrame())
                        } else {
                            memory.evidence
                        },
                        lastEvidenceAtMs = if (event.hasPaymentEvidence) {
                            event.timestampMs
                        } else {
                            memory.lastEvidenceAtMs
                        }
                    )
                )
            }
        }

        else -> Transition(SceneState.CAPTURING, memory)
    }

    private fun reduceCooldown(memory: SceneMemory, nowMs: Long): Transition =
        if (nowMs >= memory.cooldownUntilMs) {
            // 冷却结束必须重新累计两帧，因此记忆清零后回到 ARMED。
            rearm(nowMs)
        } else {
            // 冷却期内任何升级事件都被吞掉，旧证据不能推进状态。
            Transition(SceneState.COOLDOWN, memory)
        }

    private fun arm(nowMs: Long, frame: Frame? = null): Transition = Transition(
        SceneState.ARMED,
        SceneMemory(
            evidence = if (frame != null) EvidenceCounter.onFrame(EvidenceSnapshot(), frame) else EvidenceSnapshot(),
            armedAtMs = nowMs,
            lastEvidenceAtMs = if (frame != null) frame.timestampMs else nowMs
        )
    )

    private fun rearm(nowMs: Long): Transition = Transition(
        SceneState.ARMED,
        SceneMemory(armedAtMs = nowMs, lastEvidenceAtMs = nowMs)
    )

    private fun Event.FRAME.toFrame(): Frame =
        Frame(packageName, hasPaymentEvidence, timestampMs, sessionId)
}
