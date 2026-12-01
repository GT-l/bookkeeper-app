package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D6：确认弹窗节流。只控制人工确认频率，被节流的交易仍保留待确认状态。 */
class ConfirmationThrottleTest {

    private val now = 1_800_000_000_000L

    private fun emptyState() = ConfirmationThrottle.ThrottleState(
        sessionPrompted = emptySet(),
        clueLastAtMs = emptyMap(),
        lastPromptAtMs = 0L,
        sessionRejected = emptySet(),
        promptedBillIds = emptySet()
    )

    private fun clue(orderId: String = "4200001234567890", billTime: Long = 9_000L) =
        ConfirmationThrottle.Clue(
            orderId = orderId,
            merchant = "某商户",
            amountFen = 1_990L,
            billTimeMillis = billTime,
            sessionId = "s1"
        )

    @Test
    fun `同会话只弹一次`() {
        val state = emptyState()
        assertTrue(ConfirmationThrottle.shouldPrompt(state, clue(), "s1", now))
        val prompted = ConfirmationThrottle.onPrompted(state, clue(), "s1", now, 11L)
        assertFalse(ConfirmationThrottle.shouldPrompt(prompted, clue(), "s1", now + 61_000L))
        assertEquals(setOf("s1"), prompted.sessionPrompted)
    }

    @Test
    fun `十分钟内相同指纹不弹`() {
        val first = clue(orderId = "4200001234567890", billTime = 9_000L)
        val prompted = ConfirmationThrottle.onPrompted(emptyState(), first, "s1", now, 11L)
        val sameClueOtherSession = first.copy(sessionId = "s2")
        // 全局 60 秒间隔已过，但同一指纹仍在 10 分钟窗口内
        assertFalse(
            ConfirmationThrottle.shouldPrompt(prompted, sameClueOtherSession, "s2", now + 61_000L)
        )
        // 超出 10 分钟后重新允许（该交易未进入待确认列表）
        assertTrue(
            ConfirmationThrottle.shouldPrompt(
                prompted, sameClueOtherSession, "s2", now + ConfirmationThrottle.CLUE_WINDOW_MS + 1L
            )
        )
    }

    @Test
    fun `六十秒全局间隔`() {
        val a = clue(orderId = "A123", billTime = 1_000L)
        val b = clue(orderId = "B456", billTime = 2_000L)
        val prompted = ConfirmationThrottle.onPrompted(emptyState(), a, "s1", now, 11L)
        assertFalse(ConfirmationThrottle.shouldPrompt(prompted, b, "s2", now + 59_999L))
        assertTrue(ConfirmationThrottle.shouldPrompt(prompted, b, "s2", now + 60_000L))
    }

    @Test
    fun `拒绝后本会话不再询问`() {
        val rejected = ConfirmationThrottle.onRejected(emptyState(), "s1")
        assertFalse(ConfirmationThrottle.shouldPrompt(rejected, clue(), "s1", now))
        assertTrue(rejected.sessionPrompted.isEmpty())
    }

    @Test
    fun `不同会话可重新弹不被上一会话拒绝永久屏蔽`() {
        var state = ConfirmationThrottle.onPrompted(emptyState(), clue("A123", 1_000L), "s1", now, 11L)
        state = ConfirmationThrottle.onRejected(state, "s1")
        val other = clue("B456", 2_000L)
        assertFalse(ConfirmationThrottle.shouldPrompt(state, other, "s1", now + 61_000L))
        assertTrue(ConfirmationThrottle.shouldPrompt(state, other, "s2", now + 61_000L))
    }

    @Test
    fun `已入账billId不弹`() {
        val c = clue(billTime = 777L)
        assertTrue(ConfirmationThrottle.shouldPrompt(emptyState(), c, "s1", now, emptySet()))
        assertFalse(ConfirmationThrottle.shouldPrompt(emptyState(), c, "s1", now, setOf(777L)))
    }

    @Test
    fun `待确认交易不重复进入弹窗`() {
        val c = clue(orderId = "A123", billTime = 99L)
        val prompted = ConfirmationThrottle.onPrompted(emptyState(), c, "s1", now, 99L)
        val later = now + ConfirmationThrottle.CLUE_WINDOW_MS + 1_000L
        // 指纹与全局间隔都已过期，但 billId 99 已在待确认列表 → 仍不弹
        assertFalse(ConfirmationThrottle.shouldPrompt(prompted, c, "s2", later))
        // 换一笔交易则允许，证明只因待确认键命中
        assertTrue(ConfirmationThrottle.shouldPrompt(prompted, c.copy(billTimeMillis = 100L), "s2", later))
    }

    @Test
    fun `expire后重新允许且状态不无限增长`() {
        val c = clue(orderId = "A123", billTime = 1_000L)
        val prompted = ConfirmationThrottle.onPrompted(emptyState(), c, "s1", now, 11L)
        val rejected = ConfirmationThrottle.onRejected(prompted, "s1")
        val expired = ConfirmationThrottle.expire(rejected, now + ConfirmationThrottle.CLUE_WINDOW_MS + 1L)
        assertTrue(expired.clueLastAtMs.isEmpty())
        assertTrue(expired.sessionPrompted.isEmpty())
        assertTrue(expired.sessionRejected.isEmpty())
        assertTrue(
            ConfirmationThrottle.shouldPrompt(
                expired, c, "s1", now + ConfirmationThrottle.CLUE_WINDOW_MS + 2L
            )
        )
    }

    @Test
    fun `指纹优先严格订单号`() {
        val a = ConfirmationThrottle.Clue("O1", "甲", 100L, 1L, "sA")
        val b = ConfirmationThrottle.Clue("O1", "乙", 999L, 2L, "sB")
        assertEquals(ConfirmationThrottle.fingerprint(a), ConfirmationThrottle.fingerprint(b))
        assertNotEquals(ConfirmationThrottle.fingerprint(a), ConfirmationThrottle.fingerprint(b.copy(orderId = "O2")))
    }

    @Test
    fun `无订单号时用可验证信息且缺失字段不猜`() {
        assertEquals(ConfirmationThrottle.fingerprint(ConfirmationThrottle.Clue()), ConfirmationThrottle.fingerprint(ConfirmationThrottle.Clue()))
        val base = ConfirmationThrottle.Clue(merchant = "甲", amountFen = 1_990L, billTimeMillis = 123L, sessionId = "s1")
        assertEquals(ConfirmationThrottle.fingerprint(base), ConfirmationThrottle.fingerprint(base.copy()))
        assertNotEquals(ConfirmationThrottle.fingerprint(base), ConfirmationThrottle.fingerprint(base.copy(amountFen = 2_000L)))
        assertNotEquals(ConfirmationThrottle.fingerprint(base), ConfirmationThrottle.fingerprint(base.copy(sessionId = "s2")))
        // 一旦有严格订单号，商户/会话变化不影响同一笔的指纹
        val withOrder = base.copy(orderId = "O1")
        assertEquals(ConfirmationThrottle.fingerprint(withOrder), ConfirmationThrottle.fingerprint(withOrder.copy(merchant = "乙", sessionId = "s2")))
    }

    @Test
    fun `纯函数不修改入参状态`() {
        val base = emptyState()
        val c = clue(billTime = 55L)
        ConfirmationThrottle.onPrompted(base, c, "s1", now, 55L)
        ConfirmationThrottle.onRejected(base, "s1")
        ConfirmationThrottle.expire(base, now + ConfirmationThrottle.CLUE_WINDOW_MS + 1L)
        assertTrue(base.sessionPrompted.isEmpty())
        assertTrue(base.sessionRejected.isEmpty())
        assertTrue(base.clueLastAtMs.isEmpty())
        assertEquals(0L, base.lastPromptAtMs)
        assertTrue(base.promptedBillIds.isEmpty())
    }
}
