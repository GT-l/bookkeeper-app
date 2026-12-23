package com.azu.bookkeeper.automation.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** 识屏请求优先级：数值越小越优先。 */
enum class RecognitionPriority(val rank: Int) {
    /** 支付成功页 / 交易完成页 / 用户主动点击：绝不合并、绝不丢弃。 */
    CRITICAL(0),
    /** 高置信关键页面变化（支付结果页候选）。 */
    HIGH(1),
    /** 普通内容变化事件 / 主动扫描：可合并、可节流。 */
    NORMAL(2),
    /** 延迟重读 / 已学习页面旁路：可被更高优先级挤掉。 */
    LOW(3)
}

/** 识屏触发来源。 */
enum class RecognitionTrigger(val mergeable: Boolean) {
    EVENT(true),
    POLL(true),
    RETRY(false),
    USER_MANUAL(false),
    NOTIFICATION(false),
    SHAKE(false),
    GESTURE(false),
    OCR_FALLBACK(true),
    LEARNED(true)
}

/** 一次识屏请求。 */
data class RecognitionRequest(
    val trigger: RecognitionTrigger,
    val priority: RecognitionPriority,
    val sessionId: Long,
    val mergeKey: String,
    val pageKey: String? = null,
    val timeoutMs: Long = 1_500L,
    val delayMs: Long = 0L
)

enum class AdmissionDecision { ACCEPT, MERGE, EVICT_AND_ACCEPT, REJECT }

/**
 * 调度策略纯函数（可 JVM 单测）：
 * - 有界队列：满时高优先级挤掉最低优先级，同级 CRITICAL 挤掉最旧；
 * - 合并：同 mergeKey + 同 trigger + 可合并优先级（NORMAL/LOW）合并为最新一次；
 * - 关键请求（CRITICAL/HIGH）绝不合并、绝不因为队列满被拒；
 * - 节流：只对 NORMAL/LOW 生效，关键事件永不被节流吞掉。
 */
object SchedulerPolicy {

    fun decide(
        queued: List<RecognitionRequest>,
        incoming: RecognitionRequest,
        capacity: Int
    ): AdmissionDecision {
        val cap = capacity.coerceAtLeast(1)
        val mergeable = incoming.trigger.mergeable &&
            incoming.priority.rank >= RecognitionPriority.NORMAL.rank
        if (mergeable && queued.any {
                it.mergeKey == incoming.mergeKey &&
                    it.trigger == incoming.trigger &&
                    it.priority.rank >= RecognitionPriority.NORMAL.rank
            }
        ) {
            return AdmissionDecision.MERGE
        }
        if (queued.size < cap) return AdmissionDecision.ACCEPT
        val worstRank = queued.maxOf { it.priority.rank }
        if (incoming.priority.rank < worstRank) return AdmissionDecision.EVICT_AND_ACCEPT
        if (incoming.priority == RecognitionPriority.CRITICAL && worstRank == RecognitionPriority.CRITICAL.rank) {
            // 全是关键事件时，挤掉最早入队的那个（保留最新支付结果）
            return AdmissionDecision.EVICT_AND_ACCEPT
        }
        return AdmissionDecision.REJECT
    }

    /** 需要被挤掉的任务下标：最低优先级里最早入队的那个。 */
    fun evictIndex(queued: List<RecognitionRequest>): Int {
        val worstRank = queued.maxOf { it.priority.rank }
        return queued.indexOfFirst { it.priority.rank == worstRank }.coerceAtLeast(0)
    }

    /** 节流：仅普通/低优先级；关键事件永不节流。 */
    fun shouldThrottle(
        priority: RecognitionPriority,
        lastAcceptedAtMs: Long,
        nowMs: Long,
        minIntervalMs: Long
    ): Boolean {
        if (priority.rank < RecognitionPriority.NORMAL.rank) return false
        if (lastAcceptedAtMs <= 0L) return false
        val delta = nowMs - lastAcceptedAtMs
        // 时钟回拨（delta < 0）不节流，避免任务永久被卡
        return delta in 0 until minIntervalMs
    }

    /** 页面切换后，旧页面的普通任务是否应作废。 */
    fun isSupersededPageTask(
        taskPageKey: String?,
        currentPageKey: String?,
        priority: RecognitionPriority
    ): Boolean {
        if (taskPageKey == null || currentPageKey == null) return false
        if (priority.rank < RecognitionPriority.NORMAL.rank) return false
        return taskPageKey != currentPageKey
    }
}

/** 调度器统计快照（诊断页展示 + 验收证据）。 */
data class SchedulerStats(
    val enqueued: Long = 0L,
    val merged: Long = 0L,
    val evicted: Long = 0L,
    val rejected: Long = 0L,
    val throttled: Long = 0L,
    val executed: Long = 0L,
    val failed: Long = 0L,
    val timedOut: Long = 0L,
    val staleDropped: Long = 0L,
    val scanRejected: Long = 0L,
    val peakQueue: Int = 0,
    val queueSize: Int = 0,
    val activeTasks: Int = 0,
    val lastLatencyMs: Long = 0L,
    val lastFailure: String = ""
)

/**
 * 统一识屏调度器（阶段 C）。
 *
 * 接管所有识屏入口（无障碍事件 / 主动扫描 / 延迟重读 / OCR 兜底 / 已学习页面），
 * 取代旧版「每个事件直接 scope.launch」的无界并发：
 * 1. 有界队列 + 固定数量 worker（默认 2，即单次节点采集并发上限）；
 * 2. 重复事件合并、高频事件节流、最新页面优先、旧页面普通任务作废；
 * 3. 同类主动扫描单飞（上一轮未结束不启动下一轮）；
 * 4. 单任务超时（超时只作废结果，不假设能中断底层 Binder）；
 * 5. OCR 独立信号量（默认并发 1），等待超时返回 null；
 * 6. 连接会话隔离：旧会话任务不执行，旧会话结果由调用方再校验 sessionId；
 * 7. 队列积压 / 耗时 / 失败统计。
 */
class ScreenRecognitionScheduler(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val workerCount: Int = DEFAULT_WORKERS,
    private val ocrConcurrency: Int = DEFAULT_OCR_CONCURRENCY,
    private val eventThrottleMs: Long = DEFAULT_EVENT_THROTTLE_MS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L }
) {

    private class QueuedTask(
        val request: RecognitionRequest,
        val sequence: Long,
        val notBeforeMs: Long,
        val block: suspend () -> Unit
    )

    private val lock = Any()
    private val queue = ArrayList<QueuedTask>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val ocrSemaphore = Semaphore(ocrConcurrency.coerceAtLeast(1))

    private var scope: CoroutineScope? = null
    private var workers: List<Job> = emptyList()

    @Volatile
    private var currentSession: Long = 0L

    @Volatile
    private var currentPageKey: String? = null

    @Volatile
    private var lastAcceptedAtMs: Long = 0L

    private val sequenceGen = AtomicLong(0L)
    private val scanInFlight = AtomicBoolean(false)
    private val activeTasks = AtomicInteger(0)

    private val enqueued = AtomicLong(0L)
    private val merged = AtomicLong(0L)
    private val evicted = AtomicLong(0L)
    private val rejected = AtomicLong(0L)
    private val throttled = AtomicLong(0L)
    private val executed = AtomicLong(0L)
    private val failed = AtomicLong(0L)
    private val timedOut = AtomicLong(0L)
    private val staleDropped = AtomicLong(0L)
    private val scanRejected = AtomicLong(0L)
    private val peakQueue = AtomicInteger(0)
    private val lastLatencyMs = AtomicLong(0L)

    @Volatile
    private var lastFailure: String = ""

    /** 开启一个新连接会话（旧会话的 worker 与队列全部作废）。 */
    fun openSession(sessionId: Long) {
        closeSession(currentSession)
        synchronized(lock) {
            currentSession = sessionId
            currentPageKey = null
            lastAcceptedAtMs = 0L
            scanInFlight.set(false)
            queue.clear()
        }
        val newScope = CoroutineScope(SupervisorJob())
        scope = newScope
        val count = workerCount.coerceIn(1, 4)
        workers = (0 until count).map { index ->
            newScope.launch { workerLoop(sessionId, index) }
        }
    }

    /** 关闭会话：取消 worker、清空队列、作废所有在途结果。幂等。 */
    fun closeSession(sessionId: Long) {
        if (sessionId == 0L) return
        val jobs: List<Job>
        val sc: CoroutineScope?
        synchronized(lock) {
            if (currentSession != sessionId && currentSession != 0L) return
            currentSession = 0L
            queue.clear()
            jobs = workers
            workers = emptyList()
            sc = scope
            scope = null
            scanInFlight.set(false)
        }
        jobs.forEach { runCatching { it.cancel() } }
        runCatching { sc?.cancel() }
    }

    fun isCurrentSession(sessionId: Long): Boolean =
        sessionId != 0L && sessionId == currentSession

    /** 更新当前页面指纹；旧页面的普通任务会被作废。 */
    fun markCurrentPage(pageKey: String?) {
        currentPageKey = pageKey
        synchronized(lock) {
            queue.removeAll { task ->
                SchedulerPolicy.isSupersededPageTask(
                    task.request.pageKey, pageKey, task.request.priority
                )
            }
        }
    }

    fun currentPage(): String? = currentPageKey

    /**
     * 提交一个识屏任务。返回 true 表示被接受（ACCEPT / MERGE / EVICT_AND_ACCEPT），
     * false 表示被拒绝、被节流或会话已失效。
     */
    fun submit(request: RecognitionRequest, block: suspend () -> Unit): Boolean {
        if (!isCurrentSession(request.sessionId)) {
            staleDropped.incrementAndGet()
            return false
        }
        val now = clock()
        if (SchedulerPolicy.shouldThrottle(request.priority, lastAcceptedAtMs, now, eventThrottleMs)) {
            throttled.incrementAndGet()
            return false
        }
        synchronized(lock) {
            if (!isCurrentSession(request.sessionId)) {
                staleDropped.incrementAndGet()
                return false
            }
            val snapshot = queue.map { it.request }
            val decision = SchedulerPolicy.decide(snapshot, request, capacity)
            when (decision) {
                AdmissionDecision.REJECT -> {
                    rejected.incrementAndGet()
                    return false
                }
                AdmissionDecision.MERGE -> {
                    // 同 key 合并：用最新请求替换旧的（保留最新页面状态）
                    val idx = queue.indexOfFirst {
                        it.request.mergeKey == request.mergeKey &&
                            it.request.trigger == request.trigger
                    }
                    if (idx >= 0) {
                        queue[idx] = QueuedTask(
                            request, sequenceGen.incrementAndGet(), now + request.delayMs, block
                        )
                        merged.incrementAndGet()
                    } else {
                        enqueueLocked(request, block, now)
                    }
                }
                AdmissionDecision.EVICT_AND_ACCEPT -> {
                    val idx = SchedulerPolicy.evictIndex(snapshot)
                    if (idx in queue.indices) {
                        // 排队中的扫描还未进入 finally，被挤出时必须释放单飞标志。
                        if (queue.removeAt(idx).request.trigger == RecognitionTrigger.POLL) {
                            scanInFlight.set(false)
                        }
                        evicted.incrementAndGet()
                    }
                    enqueueLocked(request, block, now)
                }
                AdmissionDecision.ACCEPT -> enqueueLocked(request, block, now)
            }
        }
        signal.trySend(Unit)
        return true
    }

    private fun enqueueLocked(request: RecognitionRequest, block: suspend () -> Unit, now: Long) {
        queue.add(
            QueuedTask(request, sequenceGen.incrementAndGet(), now + request.delayMs, block)
        )
        enqueued.incrementAndGet()
        val size = queue.size
        while (true) {
            val peak = peakQueue.get()
            if (size <= peak || peakQueue.compareAndSet(peak, size)) break
        }
    }

    /** 延迟任务（节点重读等），按优先级进入同一队列，不在主线程 Handler 里读节点。 */
    fun scheduleDelayed(
        sessionId: Long,
        delayMs: Long,
        priority: RecognitionPriority,
        mergeKey: String,
        pageKey: String? = null,
        timeoutMs: Long = 1_500L,
        block: suspend () -> Unit
    ): Boolean = submit(
        RecognitionRequest(
            trigger = RecognitionTrigger.RETRY,
            priority = priority,
            sessionId = sessionId,
            mergeKey = mergeKey,
            pageKey = pageKey,
            timeoutMs = timeoutMs,
            delayMs = delayMs
        ),
        block
    )

    /**
     * 主动扫描单飞：上一轮未结束时直接返回 false，不排队、不重复启动下一轮。
     * 只允许一个在途扫描；扫描结束（无论成功失败）自动释放。
     */
    fun submitScan(
        sessionId: Long,
        mergeKey: String = "poll",
        block: suspend () -> Unit
    ): Boolean {
        if (!isCurrentSession(sessionId)) {
            staleDropped.incrementAndGet()
            return false
        }
        if (!synchronized(lock) { isCurrentSession(sessionId) && scanInFlight.compareAndSet(false, true) }) {
            scanRejected.incrementAndGet()
            return false
        }
        val accepted = submit(
            RecognitionRequest(
                trigger = RecognitionTrigger.POLL,
                priority = RecognitionPriority.NORMAL,
                sessionId = sessionId,
                mergeKey = mergeKey,
                timeoutMs = 4_000L
            )
        ) {
            try {
                block()
            } finally {
                releaseScan(sessionId)
            }
        }
        if (!accepted) releaseScan(sessionId)
        return accepted
    }

    private fun releaseScan(sessionId: Long) = synchronized(lock) {
        if (isCurrentSession(sessionId)) scanInFlight.set(false)
    }

    /** OCR 并发限制：拿不到许可返回 null，不阻塞、不无限排队。 */
    suspend fun <T> withOcrPermit(waitMs: Long = 2_000L, block: suspend () -> T): T? {
        val acquired = withTimeoutOrNull(waitMs) {
            ocrSemaphore.acquire()
            true
        } ?: return null
        return try {
            block()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            lastFailure = "ocr: ${t.javaClass.simpleName}: ${t.message}"
            null
        } finally {
            ocrSemaphore.release()
        }
    }

    fun stats(): SchedulerStats = SchedulerStats(
        enqueued = enqueued.get(),
        merged = merged.get(),
        evicted = evicted.get(),
        rejected = rejected.get(),
        throttled = throttled.get(),
        executed = executed.get(),
        failed = failed.get(),
        timedOut = timedOut.get(),
        staleDropped = staleDropped.get(),
        scanRejected = scanRejected.get(),
        peakQueue = peakQueue.get(),
        queueSize = synchronized(lock) { queue.size },
        activeTasks = activeTasks.get(),
        lastLatencyMs = lastLatencyMs.get(),
        lastFailure = lastFailure
    )

    fun resetStats() {
        listOf(
            enqueued, merged, evicted, rejected, throttled, executed, failed,
            timedOut, staleDropped, scanRejected, lastLatencyMs
        ).forEach { it.set(0L) }
        peakQueue.set(0)
        lastFailure = ""
    }

    private suspend fun workerLoop(sessionId: Long, workerIndex: Int) {
        val sc = scope ?: return
        while (sc.isActive && isCurrentSession(sessionId)) {
            val task = pollReadyTask(sessionId)
            if (task != null) {
                runTask(task, sessionId)
                continue
            }
            val waitMs = nextWaitMs()
            if (waitMs == null) {
                withTimeoutOrNull(WORKER_IDLE_POLL_MS) { signal.receive() }
            } else {
                withTimeoutOrNull(waitMs.coerceIn(1L, WORKER_IDLE_POLL_MS)) { signal.receive() }
            }
        }
    }

    private fun pollReadyTask(sessionId: Long): QueuedTask? {
        val now = clock()
        synchronized(lock) {
            if (!isCurrentSession(sessionId)) return null
            val idx = queue.indices
                .filter { queue[it].notBeforeMs <= now }
                .sortedWith(
                    compareBy<Int> { queue[it].request.priority.rank }
                        .thenBy { queue[it].sequence }
                )
                .firstOrNull() ?: return null
            return queue.removeAt(idx)
        }
    }

    private fun nextWaitMs(): Long? {
        val now = clock()
        synchronized(lock) {
            if (queue.isEmpty()) return null
            return queue.minOf { it.notBeforeMs - now }.coerceAtLeast(1L)
        }
    }

    private suspend fun runTask(task: QueuedTask, sessionId: Long) {
        val req = task.request
        if (!isCurrentSession(sessionId) ||
            SchedulerPolicy.isSupersededPageTask(req.pageKey, currentPageKey, req.priority)
        ) {
            staleDropped.incrementAndGet()
            return
        }
        val started = clock()
        activeTasks.incrementAndGet()
        try {
            val done = withTimeoutOrNull(req.timeoutMs.coerceAtLeast(50L)) { task.block() }
            if (done == null) {
                timedOut.incrementAndGet()
            } else {
                executed.incrementAndGet()
            }
            lastLatencyMs.set((clock() - started).coerceAtLeast(0L))
        } catch (c: CancellationException) {
            // 子任务主动取消或内部超时不能让常驻 worker 永久退出。
            currentCoroutineContext().ensureActive()
            failed.incrementAndGet()
            lastFailure = "${req.trigger.name}: ${c.javaClass.simpleName}"
        } catch (t: Throwable) {
            failed.incrementAndGet()
            lastFailure = "${req.trigger.name}: ${t.javaClass.simpleName}: ${t.message}".take(160)
        } finally {
            activeTasks.decrementAndGet()
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = 16
        const val DEFAULT_WORKERS = 2
        const val DEFAULT_OCR_CONCURRENCY = 1
        const val DEFAULT_EVENT_THROTTLE_MS = 120L
        private const val WORKER_IDLE_POLL_MS = 500L
    }
}
