package com.azu.bookkeeper.automation.capture

import java.util.UUID

/**
 * D7：支付页面会话守卫（有明确状态与生命周期的 class，纯 JVM，无 Android 依赖）。
 *
 * 生命周期：startOrReuse（前台包变化即终止旧会话并新建）→ onEvidence（收集证据）
 * → canSubmit / markSubmitted（一次会话只允许一次提交）→ onPackageLeft / expire（回收）。
 *
 * 记账铁律：宁可漏记不可错记；不猜金额。
 * 本类只维护「会话身份 + 证据 + 提交资格」，不产生候选、不补金额、不提交记账。
 *
 * 状态有界：[sessions] / [consumedOrderIds] 均为 LinkedHashMap 并设上限；
 * [expire] 按 startedAtMs 清理过期会话与消费记录，临时状态不会无限增长。
 * 当前会话用 @Volatile 保存，所有变更在 synchronized 块内完成。
 *
 * 不使用正则；sessionId 一律 [UUID.randomUUID]。
 */
class CaptureSessionGuard {

    data class Session(
        val id: String,
        val packageName: String,
        val startedAtMs: Long,
        val submittedOrderIds: Set<String>,
        val evidence: Set<String>,
        val consumed: Boolean
    )

    companion object {
        /** 有界上限：同时保留的会话数。 */
        const val MAX_SESSIONS = 64
    }

    private val lock = Any()

    /** 当前前台会话；读写都在 [lock] 内，@Volatile 保证跨线程可见。 */
    @Volatile
    private var currentSession: Session? = null

    /** sessionId → 会话，按插入顺序保留，便于淘汰最旧条目。 */
    private val sessions = LinkedHashMap<String, Session>()

    /** 已消费的订单号 → 消费时刻（取该会话 startedAtMs，便于 expire 按时间清理）。 */
    private val consumedOrderIds = LinkedHashMap<String, Long>()

    /**
     * 前台包名变化时终止旧会话并新建唯一会话；同包且未消费的会话直接复用。
     * 旧会话连同其临时证据一起丢弃，因此新会话必须重新收集证据。
     */
    fun startOrReuse(packageName: String, nowMs: Long): Session = synchronized(lock) {
        val pkg = packageName.trim()
        val cur = currentSession
        if (cur != null && cur.packageName == pkg && !cur.consumed) {
            return@synchronized cur
        }
        if (cur != null) {
            // 终止旧会话：置为已消费并清掉临时证据，保留到 expire 统一回收，
            // 这样持有旧 sessionId 的调用方也无法再次提交。
            sessions[cur.id] = cur.copy(consumed = true, evidence = emptySet())
        }
        val session = Session(
            id = UUID.randomUUID().toString(),
            packageName = pkg,
            startedAtMs = nowMs,
            submittedOrderIds = emptySet(),
            evidence = emptySet(),
            consumed = false
        )
        sessions[session.id] = session
        evictIfNeeded()
        currentSession = session
        session
    }

    /** 记录一条证据；返回 true 表示该会话新增了证据（重复证据返回 false）。 */
    fun onEvidence(sessionId: String, evidence: String): Boolean = synchronized(lock) {
        val value = evidence.trim()
        if (value.isEmpty()) return@synchronized false
        val session = sessions[sessionId] ?: return@synchronized false
        if (session.consumed || session.evidence.contains(value)) return@synchronized false
        val updated = session.copy(evidence = session.evidence + value)
        sessions[sessionId] = updated
        // currentSession 与 sessions 必须同步：否则 current() 读到的还是旧对象，
        // 表现为证据加了但「当前会话证据数」始终为 0。
        if (currentSession?.id == sessionId) currentSession = updated
        true
    }

    /**
     * 是否允许提交：会话必须存在、未被消费、尚未提交过，且订单号未被消费。
     * 只回答资格，不代表已支付、不自动记账。
     */
    fun canSubmit(sessionId: String, orderId: String?): Boolean = synchronized(lock) {
        val session = sessions[sessionId] ?: return@synchronized false
        if (session.consumed) return@synchronized false
        if (session.submittedOrderIds.isNotEmpty()) return@synchronized false
        val oid = orderId?.trim().orEmpty()
        if (oid.isNotEmpty() && consumedOrderIds.containsKey(oid)) return@synchronized false
        true
    }

    /** 标记提交：会话置为 consumed，登记订单号；对同一会话重复调用不会再次生效。 */
    fun markSubmitted(sessionId: String, orderId: String?): Unit = synchronized(lock) {
        val session = sessions[sessionId] ?: return@synchronized
        val oid = orderId?.trim().orEmpty()
        val updated = session.copy(
            consumed = true,
            submittedOrderIds = if (oid.isEmpty()) {
                session.submittedOrderIds
            } else {
                session.submittedOrderIds + oid
            }
        )
        sessions[sessionId] = updated
        if (currentSession?.id == sessionId) currentSession = updated
        if (oid.isNotEmpty() && !consumedOrderIds.containsKey(oid)) {
            consumedOrderIds[oid] = session.startedAtMs
        }
    }

    /** 离开前台包：清理该包名的会话与临时证据；订单消费记录保留至 expire。 */
    fun onPackageLeft(packageName: String): Unit = synchronized(lock) {
        val pkg = packageName.trim()
        val doomed = sessions.values.filter { it.packageName == pkg }.map { it.id }
        doomed.forEach { sessions.remove(it) }
        if (currentSession?.packageName == pkg) currentSession = null
    }

    /** 按会话起始时间清理过期会话与订单消费记录，保持 Map 有界。 */
    fun expire(nowMs: Long, lifetimeMs: Long = 300_000L): Unit = synchronized(lock) {
        val si = sessions.values.iterator()
        while (si.hasNext()) {
            if (nowMs - si.next().startedAtMs >= lifetimeMs) si.remove()
        }
        val oi = consumedOrderIds.entries.iterator()
        while (oi.hasNext()) {
            if (nowMs - oi.next().value >= lifetimeMs) oi.remove()
        }
        val cur = currentSession
        if (cur != null && !sessions.containsKey(cur.id)) currentSession = null
    }

    /** 当前前台包对应的会话；包名不匹配或无会话时返回 null。 */
    fun current(packageName: String): Session? = synchronized(lock) {
        val cur = currentSession
        if (cur != null && cur.packageName == packageName.trim()) cur else null
    }

    /** 淘汰最旧条目；保持会话与订单消费记录都有界。必须在 [lock] 内调用。 */
    private fun evictIfNeeded() {
        while (sessions.size > MAX_SESSIONS) {
            val oldest = sessions.keys.firstOrNull() ?: break
            sessions.remove(oldest)
            if (currentSession?.id == oldest) currentSession = null
        }
        while (consumedOrderIds.size > MAX_SESSIONS * 4) {
            val oldest = consumedOrderIds.keys.firstOrNull() ?: break
            consumedOrderIds.remove(oldest)
        }
    }
}
