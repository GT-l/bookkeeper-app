package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D9：采集重试闸门，复用 OcrFailureBackoff 的退避阈值。 */
class CaptureRetryPolicyTest {

    @Test
    fun `空闲状态一律禁止重试`() {
        assertFalse(CaptureRetryPolicy.allowed("IDLE", true, 0))
        assertFalse(CaptureRetryPolicy.shouldRetry("IDLE", true, 0, 0L, 60_000L))
    }

    @Test
    fun `非白名单包一律禁止重试`() {
        assertFalse(CaptureRetryPolicy.allowed("CAPTURING", false, 0))
        assertFalse(CaptureRetryPolicy.shouldRetry("CAPTURING", false, 0, 0L, 60_000L))
    }

    @Test
    fun `已武装只允许轻量文本检查不允许OCR重试`() {
        assertFalse(CaptureRetryPolicy.allowed("ARMED", true, 0))
        assertFalse(CaptureRetryPolicy.allowed("ARMED", true, 2, "支付成功"))
        assertFalse(CaptureRetryPolicy.shouldRetry("ARMED", true, 0, 0L, 60_000L))
    }

    @Test
    fun `采集中且白名单包允许全速重试`() {
        assertTrue(CaptureRetryPolicy.allowed("CAPTURING", true, 0))
        assertTrue(CaptureRetryPolicy.shouldRetry("CAPTURING", true, 0, 0L, 20_000L))
    }

    @Test
    fun `冷却状态不重试`() {
        assertFalse(CaptureRetryPolicy.allowed("COOLDOWN", true, 0))
        assertFalse(CaptureRetryPolicy.shouldRetry("COOLDOWN", true, 1, 0L, 60_000L))
    }

    @Test
    fun `连续失败退避未到不重试`() {
        // 失败 1 次 → intervalFor(1)=30s，仅过去 9s 不放行。
        assertFalse(CaptureRetryPolicy.shouldRetry("CAPTURING", true, 1, 1_000L, 10_000L))
    }

    @Test
    fun `退避到点允许重试`() {
        assertTrue(CaptureRetryPolicy.shouldRetry("CAPTURING", true, 1, 1_000L, 31_000L))
        assertFalse(CaptureRetryPolicy.shouldRetry("CAPTURING", true, 3, 1_000L, 30_000L))
        assertTrue(CaptureRetryPolicy.shouldRetry("CAPTURING", true, 3, 1_000L, 121_000L))
    }

    @Test
    fun `时钟倒退拒绝重试`() {
        assertFalse(CaptureRetryPolicy.shouldRetry("CAPTURING", true, 0, 10_000L, 1_000L))
    }

    @Test
    fun `退避间隔转发冻结对象`() {
        assertEquals(OcrFailureBackoff.intervalFor(0), CaptureRetryPolicy.nextBackoffMs(0))
        assertEquals(30_000L, CaptureRetryPolicy.nextBackoffMs(1))
        assertEquals(60_000L, CaptureRetryPolicy.nextBackoffMs(2))
        assertEquals(OcrFailureBackoff.MAX_INTERVAL_MS, CaptureRetryPolicy.nextBackoffMs(99))
    }
}
