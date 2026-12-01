package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D8：通知武装闸门。只返回资格，不代表已支付；90s 窗口；同通知幂等不刷新。 */
class NotificationArmingGuardTest {

    private val now = 1_800_000_000_000L
    private val wechat = PaymentScreenRecognizer.WECHAT

    private fun emptyState() = NotificationArmingGuard.ArmState(emptySet(), emptyMap())

    @Test
    fun `90秒内白名单包内视为已武装`() {
        val state = NotificationArmingGuard.arm(emptyState(), "n1", now)
        assertEquals(setOf("n1"), state.consumedIds)
        assertEquals(now, state.armedAtMs["n1"])
        assertTrue(
            NotificationArmingGuard.isArmed(state, now + 89_999, true, wechat)
        )
    }

    @Test
    fun `超过90秒失效`() {
        val state = NotificationArmingGuard.arm(emptyState(), "n1", now)
        assertFalse(
            NotificationArmingGuard.isArmed(
                state, now + NotificationArmingGuard.ARM_WINDOW_MS, true, wechat
            )
        )
    }

    @Test
    fun `同一通知重复arm不刷新有效期`() {
        val first = NotificationArmingGuard.arm(emptyState(), "n1", now)
        val again = NotificationArmingGuard.arm(first, "n1", now + 10_000L)
        assertEquals(now, again.armedAtMs["n1"])
        // 若被刷新，这里就会误判为仍在窗口内
        assertFalse(NotificationArmingGuard.isArmed(again, now + 95_000L, true, wechat))
    }

    @Test
    fun `不同通知互相独立`() {
        val one = NotificationArmingGuard.arm(emptyState(), "n1", now)
        val two = NotificationArmingGuard.arm(one, "n2", now + 50_000L)
        assertEquals(setOf("n1", "n2"), two.consumedIds)
        assertEquals(2, two.armedAtMs.size)
        assertEquals(now, two.armedAtMs["n1"])
        assertTrue(NotificationArmingGuard.isArmed(two, now + 60_000L, true, wechat))
    }

    @Test
    fun `非白名单或非支付包都不武装`() {
        val state = NotificationArmingGuard.arm(emptyState(), "n1", now)
        assertFalse(NotificationArmingGuard.isArmed(state, now + 1_000L, false, wechat))
        assertFalse(
            NotificationArmingGuard.isArmed(state, now + 1_000L, true, "com.example.other")
        )
        assertTrue(NotificationArmingGuard.isArmed(state, now + 1_000L, true, wechat))
    }

    @Test
    fun `过期清理移除陈旧条目并保留未过期条目`() {
        val one = NotificationArmingGuard.arm(emptyState(), "n1", now)
        val two = NotificationArmingGuard.arm(one, "n2", now + 10_000L)
        val kept = NotificationArmingGuard.expire(two, now + 50_000L)
        assertEquals(setOf("n1", "n2"), kept.armedAtMs.keys)
        assertEquals(setOf("n1", "n2"), kept.consumedIds)

        val expired = NotificationArmingGuard.expire(two, now + 100_000L)
        assertTrue(expired.armedAtMs.isEmpty())
        assertTrue(expired.consumedIds.isEmpty())
        assertFalse(NotificationArmingGuard.isArmed(expired, now + 100_000L, true, wechat))
    }

    @Test
    fun `已消费通知不重复触发`() {
        val first = NotificationArmingGuard.arm(emptyState(), "n1", now)
        val again = NotificationArmingGuard.arm(first, "n1", now + 1_000L)
        assertEquals(1, again.consumedIds.size)
        assertEquals(1, again.armedAtMs.size)
        assertEquals(now, again.armedAtMs["n1"])
    }

    @Test
    fun `支付包子进程归一化后仍可武装`() {
        val state = NotificationArmingGuard.arm(emptyState(), "n1", now)
        assertTrue(
            NotificationArmingGuard.isArmed(state, now + 1_000L, true, "com.tencent.mm:tools")
        )
    }

    @Test
    fun `空状态不武装`() {
        assertFalse(
            NotificationArmingGuard.isArmed(emptyState(), now, true, wechat)
        )
    }

    @Test
    fun `纯函数不修改入参状态`() {
        val base = emptyState()
        NotificationArmingGuard.arm(base, "n1", now)
        assertTrue(base.consumedIds.isEmpty())
        assertTrue(base.armedAtMs.isEmpty())
    }
}
