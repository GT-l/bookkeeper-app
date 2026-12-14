package com.azu.bookkeeper.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.5.4：系统静默杀死进程的心跳判据。 */
class ProcessLivenessGuardTest {

    private val now = 1_800_000_000_000L

    @Test
    fun `开关关闭时心跳过期不算被杀`() {
        assertFalse(ProcessLivenessGuard.wasKilledBySystem(false, now - 10 * 60_000L, now))
    }

    @Test
    fun `没有心跳记录不算被杀`() {
        assertFalse(ProcessLivenessGuard.wasKilledBySystem(true, 0L, now))
    }

    @Test
    fun `心跳新鲜不算被杀`() {
        assertFalse(ProcessLivenessGuard.wasKilledBySystem(true, now - 30_000L, now))
    }

    @Test
    fun `自动化开着且心跳超时判定被杀`() {
        assertTrue(ProcessLivenessGuard.wasKilledBySystem(true, now - 5 * 60_000L, now))
    }

    @Test
    fun `阈值边界不误报`() {
        assertFalse(
            ProcessLivenessGuard.wasKilledBySystem(
                true, now - ProcessLivenessGuard.STALE_MS, now
            )
        )
        assertTrue(
            ProcessLivenessGuard.wasKilledBySystem(
                true, now - ProcessLivenessGuard.STALE_MS - 1L, now
            )
        )
    }

    @Test
    fun `时钟回拨不算被杀`() {
        assertFalse(ProcessLivenessGuard.wasKilledBySystem(true, now + 60_000L, now))
    }
}
