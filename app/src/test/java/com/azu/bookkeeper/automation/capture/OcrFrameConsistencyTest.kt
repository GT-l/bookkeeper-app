package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D4：截图帧与提交现场一致性，「宁可漏记不可错记」的时序闸门。 */
class OcrFrameConsistencyTest {

    private fun stamp(
        capturedAtMs: Long = 1_000L,
        foregroundPackage: String = "com.tencent.mm",
        sessionId: String = "session-1",
        state: String = "CAPTURING"
    ) = OcrFrameConsistency.CaptureStamp(capturedAtMs, foregroundPackage, sessionId, state)

    @Test
    fun `同包同会话同状态且未过期则一致`() {
        val frame = stamp()
        assertTrue(
            OcrFrameConsistency.matches(
                stamp = frame,
                currentPackage = "com.tencent.mm",
                currentSessionId = "session-1",
                currentState = "CAPTURING",
                nowMs = 3_000L
            )
        )
        assertEquals(
            OcrFrameConsistency.REASON_OK,
            OcrFrameConsistency.discardReason(frame, "com.tencent.mm", "session-1", "CAPTURING", 3_000L)
        )
    }

    @Test
    fun `前台包名变化整帧丢弃`() {
        val frame = stamp()
        assertFalse(OcrFrameConsistency.matches(frame, "com.eg.android.AlipayGphone", "session-1", "CAPTURING", 2_000L))
        assertEquals(
            "PACKAGE_CHANGED",
            OcrFrameConsistency.discardReason(frame, "com.eg.android.AlipayGphone", "session-1", "CAPTURING", 2_000L)
        )
    }

    @Test
    fun `会话变化整帧丢弃`() {
        val frame = stamp()
        assertFalse(OcrFrameConsistency.matches(frame, "com.tencent.mm", "session-2", "CAPTURING", 2_000L))
        assertEquals(
            "SESSION_CHANGED",
            OcrFrameConsistency.discardReason(frame, "com.tencent.mm", "session-2", "CAPTURING", 2_000L)
        )
    }

    @Test
    fun `超过五秒视为过期`() {
        val frame = stamp()
        assertFalse(OcrFrameConsistency.matches(frame, "com.tencent.mm", "session-1", "CAPTURING", 6_001L))
        assertEquals(
            "STALE",
            OcrFrameConsistency.discardReason(frame, "com.tencent.mm", "session-1", "CAPTURING", 6_001L)
        )
    }

    @Test
    fun `采集转冷却是合法状态推进`() {
        val frame = stamp()
        assertTrue(OcrFrameConsistency.matches(frame, "com.tencent.mm", "session-1", "COOLDOWN", 2_000L))
        assertEquals(
            OcrFrameConsistency.REASON_OK,
            OcrFrameConsistency.discardReason(frame, "com.tencent.mm", "session-1", "COOLDOWN", 2_000L)
        )
    }

    @Test
    fun `非法状态推进整帧丢弃`() {
        val frame = stamp()
        assertFalse(OcrFrameConsistency.matches(frame, "com.tencent.mm", "session-1", "IDLE", 2_000L))
        assertEquals(
            "STATE_INVALID",
            OcrFrameConsistency.discardReason(frame, "com.tencent.mm", "session-1", "IDLE", 2_000L)
        )
    }

    @Test
    fun `时钟倒退按陈旧处理`() {
        val frame = stamp()
        assertFalse(OcrFrameConsistency.matches(frame, "com.tencent.mm", "session-1", "CAPTURING", 500L))
        assertEquals(
            "STALE",
            OcrFrameConsistency.discardReason(frame, "com.tencent.mm", "session-1", "CAPTURING", 500L)
        )
    }

    @Test
    fun `自定义新鲜度上限生效`() {
        val frame = stamp()
        assertFalse(OcrFrameConsistency.matches(frame, "com.tencent.mm", "session-1", "CAPTURING", 9_000L))
        assertTrue(
            OcrFrameConsistency.matches(
                stamp = frame,
                currentPackage = "com.tencent.mm",
                currentSessionId = "session-1",
                currentState = "CAPTURING",
                nowMs = 9_000L,
                maxAgeMs = 10_000L
            )
        )
    }
}
