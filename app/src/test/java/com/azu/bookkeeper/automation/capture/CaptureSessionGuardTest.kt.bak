package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** D7：支付页面会话守卫。会话身份 / 证据 / 提交资格，一次会话最多提交一次。 */
class CaptureSessionGuardTest {

    private val now = 1_800_000_000_000L
    private val wechat = "com.tencent.mm"
    private val alipay = "com.eg.android.AlipayGphone"

    @Test
    fun `会话ID唯一且非空`() {
        val guard = CaptureSessionGuard()
        val first = guard.startOrReuse(wechat, now)
        val second = guard.startOrReuse(alipay, now + 1L)
        assertTrue(first.id.isNotBlank())
        assertTrue(second.id.isNotBlank())
        assertNotEquals(first.id, second.id)
    }

    @Test
    fun `同包未消费会话被复用`() {
        val guard = CaptureSessionGuard()
        val first = guard.startOrReuse(wechat, now)
        val reused = guard.startOrReuse(wechat, now + 1_000L)
        assertEquals(first.id, reused.id)
        assertEquals(now, reused.startedAtMs)
        assertTrue(reused.evidence.isEmpty())
    }

    @Test
    fun `包名变化终止旧会话`() {
        val guard = CaptureSessionGuard()
        val old = guard.startOrReuse(wechat, now)
        val fresh = guard.startOrReuse(alipay, now + 1L)
        assertNull(guard.current(wechat))
        assertEquals(fresh.id, guard.current(alipay)?.id)
        assertFalse(guard.canSubmit(old.id, null))
        assertTrue(guard.canSubmit(fresh.id, null))
    }

    @Test
    fun `新会话需要重新收集证据`() {
        val guard = CaptureSessionGuard()
        val old = guard.startOrReuse(wechat, now)
        assertTrue(guard.onEvidence(old.id, "支付成功"))
        assertEquals(1, guard.current(wechat)!!.evidence.size)
        val fresh = guard.startOrReuse(alipay, now + 1L)
        assertTrue(fresh.evidence.isEmpty())
        // 同一条证据对新会话来说是新证据
        assertTrue(guard.onEvidence(fresh.id, "支付成功"))
        assertEquals(1, guard.current(alipay)!!.evidence.size)
    }

    @Test
    fun `已提交会话禁止再次提交`() {
        val guard = CaptureSessionGuard()
        val session = guard.startOrReuse(wechat, now)
        assertTrue(guard.canSubmit(session.id, "o1"))
        guard.markSubmitted(session.id, "o1")
        assertFalse(guard.canSubmit(session.id, "o2"))
        assertFalse(guard.canSubmit(session.id, null))
        val current = guard.current(wechat)
        assertNotNull(current)
        assertTrue(current!!.consumed)
        assertEquals(setOf("o1"), current.submittedOrderIds)
    }

    @Test
    fun `订单号消费后跨会话禁止`() {
        val guard = CaptureSessionGuard()
        val first = guard.startOrReuse(wechat, now)
        guard.markSubmitted(first.id, "o1")
        val second = guard.startOrReuse(alipay, now + 1L)
        assertFalse(guard.canSubmit(second.id, "o1"))
        assertTrue(guard.canSubmit(second.id, "o2"))
    }

    @Test
    fun `包名离开清理会话与证据`() {
        val guard = CaptureSessionGuard()
        val session = guard.startOrReuse(wechat, now)
        assertTrue(guard.onEvidence(session.id, "支付成功"))
        guard.onPackageLeft(wechat)
        assertNull(guard.current(wechat))
        assertFalse(guard.onEvidence(session.id, "另一条证据"))
        assertFalse(guard.canSubmit(session.id, null))
    }

    @Test
    fun `同会话重复证据不重复计数`() {
        val guard = CaptureSessionGuard()
        val session = guard.startOrReuse(wechat, now)
        assertTrue(guard.onEvidence(session.id, "支付成功"))
        assertFalse(guard.onEvidence(session.id, "支付成功"))
        assertTrue(guard.onEvidence(session.id, "交易单号"))
        assertFalse(guard.onEvidence(session.id, "   "))
        assertEquals(2, guard.current(wechat)!!.evidence.size)
    }

    @Test
    fun `expire清理过期会话与消费记录`() {
        val guard = CaptureSessionGuard()
        val session = guard.startOrReuse(wechat, now)
        guard.markSubmitted(session.id, "o1")
        guard.expire(now + 299_999L)
        assertEquals(session.id, guard.current(wechat)?.id)
        guard.expire(now + 300_000L)
        assertNull(guard.current(wechat))
        assertFalse(guard.canSubmit(session.id, null))
        val fresh = guard.startOrReuse(alipay, now + 300_001L)
        assertTrue(guard.canSubmit(fresh.id, "o1"))
    }

    @Test
    fun `会话数量有界`() {
        val guard = CaptureSessionGuard()
        for (i in 0..CaptureSessionGuard.MAX_SESSIONS) {
            guard.startOrReuse("pkg.$i", now + i)
        }
        // 最旧的会话已被淘汰，最新的仍在
        assertNull(guard.current("pkg.0"))
        assertNotNull(guard.current("pkg.${CaptureSessionGuard.MAX_SESSIONS}"))
    }
}
