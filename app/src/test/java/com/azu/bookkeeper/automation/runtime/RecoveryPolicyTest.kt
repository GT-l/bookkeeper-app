package com.azu.bookkeeper.automation.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 阶段 E：服务恢复策略纯函数单测。 */
class RecoveryPolicyTest {

    private fun snap(
        failures: Int = 0,
        nextRetryAt: Long = 0L,
        lastAttemptAt: Long = 0L,
        userStopped: Boolean = false,
        running: Boolean = false
    ) = RecoverySnapshot(failures, nextRetryAt, lastAttemptAt, userStopped, running)

    @Test
    fun `指数退避序列 1m 5m 15m 30m 60m 封顶`() {
        assertEquals(0L, RecoveryPolicy.backoffMs(0))
        assertEquals(60_000L, RecoveryPolicy.backoffMs(1))
        assertEquals(5 * 60_000L, RecoveryPolicy.backoffMs(2))
        assertEquals(15 * 60_000L, RecoveryPolicy.backoffMs(3))
        assertEquals(30 * 60_000L, RecoveryPolicy.backoffMs(4))
        assertEquals(60 * 60_000L, RecoveryPolicy.backoffMs(5))
        assertEquals(60 * 60_000L, RecoveryPolicy.backoffMs(99))
    }

    @Test
    fun `已在运行直接返回 ALREADY_RUNNING`() {
        assertEquals(
            RecoveryOutcome.ALREADY_RUNNING,
            RecoveryPolicy.decide(snap(running = true), 10_000L)
        )
    }

    @Test
    fun `用户主动停止后不自动重启`() {
        assertEquals(
            RecoveryOutcome.USER_STOPPED,
            RecoveryPolicy.decide(snap(userStopped = true), 10_000L)
        )
    }

    @Test
    fun `五秒去重窗口内的重复请求被去重`() {
        assertEquals(
            RecoveryOutcome.DEDUPED,
            RecoveryPolicy.decide(snap(lastAttemptAt = 10_000L), 13_000L)
        )
        assertEquals(
            RecoveryOutcome.START_REQUESTED,
            RecoveryPolicy.decide(snap(lastAttemptAt = 10_000L), 16_000L)
        )
    }

    @Test
    fun `达到最大尝试次数不再自动重试`() {
        assertEquals(
            RecoveryOutcome.MAX_ATTEMPTS,
            RecoveryPolicy.decide(snap(failures = RecoveryPolicy.MAX_ATTEMPTS), 999_999_999L)
        )
        assertFalse(RecoveryPolicy.canAutoRetryAfterLimit(RecoveryPolicy.MAX_ATTEMPTS))
        assertTrue(RecoveryPolicy.canAutoRetryAfterLimit(RecoveryPolicy.MAX_ATTEMPTS - 1))
    }

    @Test
    fun `退避时间未到返回 BACKOFF 时间到才允许启动`() {
        assertEquals(
            RecoveryOutcome.BACKOFF,
            RecoveryPolicy.decide(snap(failures = 1, nextRetryAt = 70_000L), 69_999L)
        )
        assertEquals(
            RecoveryOutcome.START_REQUESTED,
            RecoveryPolicy.decide(snap(failures = 1, nextRetryAt = 70_000L), 70_000L)
        )
    }

    @Test
    fun `后台启动受限与通知异常可区分`() {
        assertEquals(
            RecoveryFailureKind.BACKGROUND_START_RESTRICTED,
            ServiceRecoveryCoordinator.classifyStartError(
                "android.app.ForegroundServiceStartNotAllowedException",
                "startForegroundService() not allowed due to mAllowStartForeground false"
            )
        )
        assertEquals(
            RecoveryFailureKind.NOTIFICATION,
            ServiceRecoveryCoordinator.classifyStartError(
                "java.lang.SecurityException",
                "Permission Denial: requires notification permission"
            )
        )
        assertEquals(
            RecoveryFailureKind.BACKGROUND_START_RESTRICTED,
            ServiceRecoveryCoordinator.classifyStartError(
                "java.lang.SecurityException", "not allowed to start service"
            )
        )
        assertEquals(
            RecoveryFailureKind.UNKNOWN,
            ServiceRecoveryCoordinator.classifyStartError("java.lang.IllegalStateException", "boom")
        )
    }
}
