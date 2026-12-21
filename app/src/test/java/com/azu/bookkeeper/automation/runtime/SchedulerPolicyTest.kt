package com.azu.bookkeeper.automation.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 阶段 C：识屏调度策略纯函数 + 调度器行为单测。 */
class SchedulerPolicyTest {

    private fun req(
        trigger: RecognitionTrigger = RecognitionTrigger.EVENT,
        priority: RecognitionPriority = RecognitionPriority.NORMAL,
        mergeKey: String = "k",
        pageKey: String? = "pkg",
        sessionId: Long = 1L
    ) = RecognitionRequest(trigger, priority, sessionId, mergeKey, pageKey)

    @Test
    fun `队列未满直接接受`() {
        assertEquals(AdmissionDecision.ACCEPT, SchedulerPolicy.decide(emptyList(), req(), 4))
    }

    @Test
    fun `普通事件同 key 合并为最新一次`() {
        val queued = listOf(req(mergeKey = "event:wx"))
        assertEquals(
            AdmissionDecision.MERGE,
            SchedulerPolicy.decide(queued, req(mergeKey = "event:wx"), 4)
        )
    }

    @Test
    fun `关键事件绝不合并`() {
        val queued = listOf(req(priority = RecognitionPriority.HIGH, mergeKey = "event:wx"))
        val incoming = req(priority = RecognitionPriority.HIGH, mergeKey = "event:wx")
        assertEquals(AdmissionDecision.ACCEPT, SchedulerPolicy.decide(queued, incoming, 4))
    }

    @Test
    fun `队列满时高优先级挤掉最低优先级`() {
        val queued = listOf(
            req(priority = RecognitionPriority.LOW, mergeKey = "a"),
            req(priority = RecognitionPriority.NORMAL, mergeKey = "b")
        )
        val incoming = req(priority = RecognitionPriority.HIGH, mergeKey = "c")
        assertEquals(AdmissionDecision.EVICT_AND_ACCEPT, SchedulerPolicy.decide(queued, incoming, 2))
        assertEquals(0, SchedulerPolicy.evictIndex(queued))
    }

    @Test
    fun `队列满时同级普通请求被拒绝`() {
        val queued = listOf(req(mergeKey = "a"), req(mergeKey = "b"))
        assertEquals(AdmissionDecision.REJECT, SchedulerPolicy.decide(queued, req(mergeKey = "c"), 2))
    }

    @Test
    fun `关键事件永不被节流而普通事件会`() {
        assertFalse(SchedulerPolicy.shouldThrottle(RecognitionPriority.CRITICAL, 1000L, 1050L, 120L))
        assertFalse(SchedulerPolicy.shouldThrottle(RecognitionPriority.HIGH, 1000L, 1050L, 120L))
        assertTrue(SchedulerPolicy.shouldThrottle(RecognitionPriority.NORMAL, 1000L, 1050L, 120L))
        assertTrue(SchedulerPolicy.shouldThrottle(RecognitionPriority.LOW, 1000L, 1050L, 120L))
    }

    @Test
    fun `时钟回拨时不节流避免任务永久卡住`() {
        assertFalse(SchedulerPolicy.shouldThrottle(RecognitionPriority.NORMAL, 2000L, 1000L, 120L))
    }

    @Test
    fun `旧页面普通任务作废而关键任务不作废`() {
        assertTrue(
            SchedulerPolicy.isSupersededPageTask("pkgA", "pkgB", RecognitionPriority.NORMAL)
        )
        assertFalse(
            SchedulerPolicy.isSupersededPageTask("pkgA", "pkgB", RecognitionPriority.CRITICAL)
        )
        assertFalse(
            SchedulerPolicy.isSupersededPageTask("pkgA", "pkgA", RecognitionPriority.NORMAL)
        )
    }

    @Test
    fun `旧会话任务被拒绝且不执行`() = runBlocking {
        val scheduler = ScreenRecognitionScheduler()
        scheduler.openSession(1L)
        val ran = AtomicBoolean(false)
        val oldAccepted = scheduler.submit(
            RecognitionRequest(RecognitionTrigger.EVENT, RecognitionPriority.HIGH, 0L, "k")
        ) { ran.set(true) }
        assertFalse(oldAccepted)
        scheduler.openSession(2L)
        val staleAccepted = scheduler.submit(
            RecognitionRequest(RecognitionTrigger.EVENT, RecognitionPriority.HIGH, 1L, "k")
        ) { ran.set(true) }
        assertFalse(staleAccepted)
        delay(80)
        assertFalse(ran.get())
        scheduler.closeSession(2L)
        assertFalse(scheduler.isCurrentSession(2L))
    }

    @Test
    fun `关键事件不合并全部执行且不节流`() = runBlocking {
        val scheduler = ScreenRecognitionScheduler(capacity = 8, workerCount = 1, eventThrottleMs = 600_000L)
        scheduler.openSession(1L)
        val count = AtomicInteger(0)
        repeat(3) { i ->
            assertTrue(
                scheduler.submit(
                    RecognitionRequest(RecognitionTrigger.EVENT, RecognitionPriority.HIGH, 1L, "k$i")
                ) { count.incrementAndGet() }
            )
        }
        withTimeout(3_000L) { while (count.get() < 3) delay(10) }
        assertEquals(3, count.get())
        scheduler.closeSession(1L)
    }

    @Test
    fun `普通事件同 key 合并只执行最后一次`() = runBlocking {
        val scheduler = ScreenRecognitionScheduler(capacity = 8, workerCount = 1, eventThrottleMs = 0L)
        scheduler.openSession(1L)
        val gate = CompletableDeferred<Unit>()
        scheduler.submit(
            RecognitionRequest(RecognitionTrigger.USER_MANUAL, RecognitionPriority.CRITICAL, 1L, "hold")
        ) { gate.await() }
        delay(50)
        val executed = AtomicInteger(0)
        repeat(5) {
            scheduler.submit(
                RecognitionRequest(RecognitionTrigger.EVENT, RecognitionPriority.NORMAL, 1L, "event:wx")
            ) { executed.incrementAndGet() }
        }
        delay(50)
        gate.complete(Unit)
        withTimeout(3_000L) { while (executed.get() < 1) delay(10) }
        delay(80)
        assertEquals(1, executed.get())
        assertTrue(scheduler.stats().merged >= 4)
        scheduler.closeSession(1L)
    }

    @Test
    fun `主动扫描单飞上一轮未结束不启动下一轮`() = runBlocking {
        val scheduler = ScreenRecognitionScheduler(capacity = 8, workerCount = 1, eventThrottleMs = 0L)
        scheduler.openSession(1L)
        val gate = CompletableDeferred<Unit>()
        val scanRuns = AtomicInteger(0)
        assertTrue(
            scheduler.submitScan(1L) {
                scanRuns.incrementAndGet()
                gate.await()
            }
        )
        // 等 worker 真正开始执行第一轮扫描
        withTimeout(2_000L) { while (scanRuns.get() < 1) delay(10) }
        assertFalse(scheduler.submitScan(1L) { scanRuns.incrementAndGet() })
        gate.complete(Unit)
        delay(80)
        assertEquals(1, scanRuns.get())
        assertTrue(scheduler.stats().scanRejected >= 1)
        scheduler.closeSession(1L)
    }

    @Test
    fun `OCR 并发限制拿不到许可返回空不阻塞`() = runBlocking {
        val scheduler = ScreenRecognitionScheduler(ocrConcurrency = 1)
        val firstEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch {
            scheduler.withOcrPermit(waitMs = 500L) {
                firstEntered.complete(Unit)
                release.await()
                "ok"
            }
        }
        firstEntered.await()
        val second = scheduler.withOcrPermit(waitMs = 50L) { "should-not-run" }
        assertNull(second)
        release.complete(Unit)
        holder.join()
        // 许可释放后可以再次获取
        assertEquals("again", scheduler.withOcrPermit(waitMs = 500L) { "again" })
    }

    @Test
    fun `任务超时记为 timedOut 且异常记为 failed`() = runBlocking {
        val scheduler = ScreenRecognitionScheduler(capacity = 4, workerCount = 1, eventThrottleMs = 0L)
        scheduler.openSession(1L)
        scheduler.submit(
            RecognitionRequest(RecognitionTrigger.USER_MANUAL, RecognitionPriority.CRITICAL, 1L, "t", timeoutMs = 80L)
        ) { delay(1_000L) }
        scheduler.submit(
            RecognitionRequest(RecognitionTrigger.USER_MANUAL, RecognitionPriority.CRITICAL, 1L, "f")
        ) { throw IllegalStateException("boom") }
        withTimeout(3_000L) {
            while (scheduler.stats().timedOut < 1L || scheduler.stats().failed < 1L) delay(10)
        }
        assertTrue(scheduler.stats().lastFailure.contains("boom"))
        scheduler.closeSession(1L)
    }

    @Test
    fun `页面切换后旧页面排队任务被作废`() = runBlocking {
        val scheduler = ScreenRecognitionScheduler(capacity = 8, workerCount = 1, eventThrottleMs = 0L)
        scheduler.openSession(1L)
        val gate = CompletableDeferred<Unit>()
        scheduler.submit(
            RecognitionRequest(RecognitionTrigger.USER_MANUAL, RecognitionPriority.CRITICAL, 1L, "hold")
        ) { gate.await() }
        delay(40)
        val oldPageRan = AtomicBoolean(false)
        scheduler.submit(
            RecognitionRequest(
                RecognitionTrigger.EVENT, RecognitionPriority.NORMAL, 1L, "old", pageKey = "pkgA"
            )
        ) { oldPageRan.set(true) }
        scheduler.markCurrentPage("pkgB")
        gate.complete(Unit)
        delay(120)
        assertFalse(oldPageRan.get())
        scheduler.closeSession(1L)
    }
}
