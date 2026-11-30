package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/** v1.3.31 P1-4 / 卡顿：非支付包与长时间无命中降频。 */
class PollIntervalPolicyTest {

    @Test
    fun `支付包内前几次保持快速`() {
        assertEquals(2_500L, PollIntervalPolicy.nextInterval(0, true))
        assertEquals(2_500L, PollIntervalPolicy.nextInterval(2, true))
    }

    @Test
    fun `支付包内长期无命中降频`() {
        assertEquals(4_000L, PollIntervalPolicy.nextInterval(5, true))
        assertEquals(6_000L, PollIntervalPolicy.nextInterval(10, true))
    }

    @Test
    fun `非支付包降频更激进`() {
        assertEquals(5_000L, PollIntervalPolicy.nextInterval(3, false))
        assertEquals(10_000L, PollIntervalPolicy.nextInterval(10, false))
    }

    @Test
    fun `读到文本清零`() {
        assertEquals(0, PollIntervalPolicy.nextMisses(9, true))
        assertEquals(4, PollIntervalPolicy.nextMisses(3, false))
    }
}
