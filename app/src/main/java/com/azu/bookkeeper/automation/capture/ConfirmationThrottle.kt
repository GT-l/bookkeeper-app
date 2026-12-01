package com.azu.bookkeeper.automation.capture

/**
 * D6：人工确认弹窗节流（独立 object，纯函数状态，无 Android 依赖）。
 *
 * 目的：控制**人工确认弹窗**的频率，而不是交易数据去重。
 * 记账铁律：宁可漏记不可错记；不猜金额。
 * 被节流的请求必须保留「待确认」状态——绝不因节流把它当无效交易删除。
 *
 * 规则（[shouldPrompt] 六条全部满足才返回 true）：
 * ① 同一会话最多弹一次；
 * ② 相同指纹 10 分钟内不重复；
 * ③ 全局连续弹窗至少间隔 60 秒；
 * ④ 用户拒绝后本会话不再询问；
 * ⑤ 已自动入账的 billId 不弹（由调用方通过 autoRecordedBillIds 传入）；
 * ⑥ 已进入待确认列表的同一交易不重复（promptedBillIds）。
 *
 * 状态是不可变值：[onPrompted] / [onRejected] / [expire] 都返回新 [ThrottleState]，绝不修改入参。
 * [expire] 在 10 分钟窗口外清空 sessionPrompted / sessionRejected 与 clueLastAtMs，
 * 保证「不同支付会话不能因上一会话拒绝而永久屏蔽」；promptedBillIds 是用户可见的待确认状态，
 * 由调用方按账单生命周期维护，expire 不清空（节流绝不吞掉待确认交易）。
 *
 * 关于 billId 口径：Clue 没有独立 billId 字段，交易的可验证稳定键是 [Clue.billTimeMillis]，
 * 因此 ⑤⑥ 均以 clue.billTimeMillis 与该交易关联（>0 才认为可比对，0 表示缺失、不猜）。
 *
 * 冻结对象只读：本对象不引用也不修改任何冻结对象；指纹只用字符串拼接 + hashCode，不使用正则。
 */
object ConfirmationThrottle {

    /** 同一线索指纹窗口：10 分钟。 */
    const val CLUE_WINDOW_MS = 600_000L

    /** 全局连续弹窗最小间隔：60 秒。 */
    const val GLOBAL_GAP_MS = 60_000L

    /**
     * 触发确认弹窗的线索。缺失字段一律用默认值（空串 / 0）占位，绝不猜。
     * orderId 非空即视为「严格订单号」（上游已按 StrictOrderId 口径校验），优先用于指纹。
     */
    data class Clue(
        val orderId: String = "",
        val merchant: String = "",
        val amountFen: Long = 0L,
        val billTimeMillis: Long = 0L,
        val sessionId: String = ""
    )

    /**
     * @param sessionPrompted 已弹过窗的会话 id（规则①）
     * @param clueLastAtMs 指纹 → 上次弹窗时刻（规则②）
     * @param lastPromptAtMs 全局上次弹窗时刻，0 表示从未弹过（规则③）
     * @param sessionRejected 用户已拒绝的会话 id（规则④）
     * @param promptedBillIds 已进入待确认列表的交易键（规则⑥）
     */
    data class ThrottleState(
        val sessionPrompted: Set<String>,
        val clueLastAtMs: Map<String, Long>,
        val lastPromptAtMs: Long,
        val sessionRejected: Set<String>,
        val promptedBillIds: Set<String>
    )

    /**
     * 纯字符串拼接 + hashCode 生成短期指纹，不使用正则。
     * 有严格订单号时只认订单号（跨会话仍指向同一笔）；
     * 否则用 商户 + 金额 + 交易时间 + 会话 的可验证信息，缺失字段用空串占位、不猜值。
     */
    fun fingerprint(clue: Clue): String {
        val orderId = clue.orderId.trim()
        if (orderId.isNotEmpty()) {
            return "ord:${orderId.hashCode().toString(16)}"
        }
        val merchant = clue.merchant.trim()
        val amount = if (clue.amountFen > 0L) clue.amountFen.toString() else ""
        val time = if (clue.billTimeMillis > 0L) clue.billTimeMillis.toString() else ""
        val session = clue.sessionId.trim()
        val payload = "$merchant|$amount|$time|$session"
        return "clue:${payload.hashCode().toString(16)}"
    }

    /**
     * 是否允许弹出人工确认框。只读 [state]，不修改任何状态（纯函数）。
     *
     * @param sessionId 当前支付会话；应与 [Clue.sessionId] 一致（由调用方保证）
     * @param autoRecordedBillIds 已自动入账的交易键（规则⑤）
     */
    fun shouldPrompt(
        state: ThrottleState,
        clue: Clue,
        sessionId: String,
        nowMs: Long,
        autoRecordedBillIds: Set<Long> = emptySet()
    ): Boolean {
        // ① 同一会话最多弹一次
        if (sessionId in state.sessionPrompted) return false

        // ② 相同指纹 10 分钟内不重复
        val lastForFingerprint = state.clueLastAtMs[fingerprint(clue)]
        if (lastForFingerprint != null && fresh(lastForFingerprint, nowMs, CLUE_WINDOW_MS)) return false

        // ③ 全局连续弹窗至少间隔 60 秒
        if (fresh(state.lastPromptAtMs, nowMs, GLOBAL_GAP_MS)) return false

        // ④ 用户拒绝后本会话不再询问
        if (sessionId in state.sessionRejected) return false

        val billKey = clue.billTimeMillis
        if (billKey > 0L) {
            // ⑤ 已自动入账的不弹
            if (billKey in autoRecordedBillIds) return false
            // ⑥ 已进入待确认列表的同一交易不重复
            if (billKey.toString() in state.promptedBillIds) return false
        }
        return true
    }

    /** 记录一次弹窗：纯函数返回新状态；billId 为 null/<=0 时不登记待确认键。 */
    fun onPrompted(
        state: ThrottleState,
        clue: Clue,
        sessionId: String,
        nowMs: Long,
        billId: Long?
    ): ThrottleState = state.copy(
        sessionPrompted = state.sessionPrompted + sessionId,
        clueLastAtMs = state.clueLastAtMs + (fingerprint(clue) to nowMs),
        lastPromptAtMs = nowMs,
        promptedBillIds = if (billId != null && billId > 0L) {
            state.promptedBillIds + billId.toString()
        } else {
            state.promptedBillIds
        }
    )

    /** 用户在本次会话点了拒绝：只影响该会话，纯函数。 */
    fun onRejected(state: ThrottleState, sessionId: String): ThrottleState =
        state.copy(sessionRejected = state.sessionRejected + sessionId)

    /**
     * 清理过期条目，避免无限增长。
     * 10 分钟窗口外的指纹移除；会话窗口整体过期后清空 sessionPrompted / sessionRejected，
     * 这样上一会话的拒绝不会跨会话永久屏蔽。
     * promptedBillIds 代表用户可见的待确认交易，不因节流过期而丢弃。
     * 未发生变化时直接返回原对象。
     */
    fun expire(state: ThrottleState, nowMs: Long): ThrottleState {
        val aliveClues = state.clueLastAtMs.filterValues { fresh(it, nowMs, CLUE_WINDOW_MS) }
        val sessionWindowExpired = !fresh(state.lastPromptAtMs, nowMs, CLUE_WINDOW_MS)
        val nextSessionPrompted = if (sessionWindowExpired) emptySet() else state.sessionPrompted
        val nextSessionRejected = if (sessionWindowExpired) emptySet() else state.sessionRejected
        if (aliveClues.size == state.clueLastAtMs.size &&
            nextSessionPrompted === state.sessionPrompted &&
            nextSessionRejected === state.sessionRejected
        ) {
            return state
        }
        return state.copy(
            sessionPrompted = nextSessionPrompted,
            clueLastAtMs = aliveClues,
            sessionRejected = nextSessionRejected
        )
    }

    /** 是否仍在窗口内；时钟回拨（age < 0）视为未过期，与项目内其他策略口径一致。 */
    private fun fresh(atMs: Long, nowMs: Long, windowMs: Long): Boolean {
        if (atMs <= 0L) return false
        return nowMs - atMs < windowMs
    }
}
