package com.azu.bookkeeper.automation.runtime

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ReaderRecoveryTest {
    @Test fun readerDoesNotRequireOptionalScreenshot() {
        val d = RuntimeDimensions(permissionGranted = true, bound = true, initialized = true, ocrAvailable = false)
        assertTrue(RuntimeStateReducer.readerReady(d))
        assertFalse(RuntimeStateReducer.readerReady(d.copy(initFailed = true)))
        assertFalse(RuntimeStateReducer.readerReady(d.copy(bound = false)))
        assertFalse(RuntimeStateReducer.readerReady(d.copy(permissionGranted = false)))
    }

    @Test fun staleDisconnectCannotInvalidateNewReader() {
        val runtime = AutomationRuntimeController
        runtime.reset()
        try {
            val old = runtime.onBound()
            val fresh = runtime.onBound()
            runtime.onInitCompleted(fresh)
            runtime.onInitFailed(old, "late", "timeout")
            runtime.onUnbound(old)
            assertTrue(runtime.isSessionActive(fresh))
            assertTrue(runtime.snapshot().initialized)
            assertFalse(runtime.snapshot().initFailed)
            runtime.onUnbound(fresh)
            assertFalse(runtime.snapshot().bound)
        } finally {
            runtime.reset()
        }
    }

    @Test fun scanRecoversAfterEviction() = runBlocking {
        val scheduler = ScreenRecognitionScheduler(capacity = 1, workerCount = 1, eventThrottleMs = 0)
        scheduler.openSession(1)
        try {
            val started = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val request = RecognitionRequest(RecognitionTrigger.EVENT, RecognitionPriority.HIGH, 1, "window")
            assertTrue(scheduler.submit(request) { started.complete(Unit); resume.await() })
            withTimeout(3000) { started.await() }
            assertTrue(scheduler.submitScan(1) { error("evicted") })
            val processed = CompletableDeferred<Unit>()
            assertTrue(scheduler.submit(request) { processed.complete(Unit) })
            resume.complete(Unit)
            withTimeout(3000) { processed.await() }
            val scanned = CompletableDeferred<Unit>()
            assertTrue(scheduler.submitScan(1) { scanned.complete(Unit) })
            withTimeout(3000) { scanned.await() }
        } finally {
            scheduler.closeSession(1)
        }
    }

    @Test fun childCancellationDoesNotKillWorker() = runBlocking {
        val scheduler = ScreenRecognitionScheduler(workerCount = 1)
        scheduler.openSession(1)
        try {
            val request = RecognitionRequest(RecognitionTrigger.EVENT, RecognitionPriority.HIGH, 1, "window")
            val ran = CompletableDeferred<Unit>()
            scheduler.submit(request) { throw CancellationException("frame expired") }
            scheduler.submit(request) { ran.complete(Unit) }
            withTimeout(3000) { ran.await() }
        } finally {
            scheduler.closeSession(1)
        }
    }
}
