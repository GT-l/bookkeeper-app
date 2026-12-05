package com.azu.bookkeeper.automation.dedup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.3.35：同一订单跨界面重复识别（金额 + 交易时间，不看备注）的回归单测。 */
class AmountTimeDedupTest {

    private val baseTime = 1_700_000_000_999L // ...000.999 秒
    private val amount = 12_345L

    @Test
    fun `同金额同秒判为同一笔`() {
        assertTrue(AmountTimeDedup.isSameBill(amount, baseTime, amount, baseTime))
    }

    @Test
    fun `成功页识屏时刻与详情页支付时间差一秒仍判同一笔`() {
        // 用户场景：成功页 15:20:07.9 识屏，详情页写 15:20:08.1 支付时间
        assertTrue(AmountTimeDedup.isSameBill(amount, 1_700_000_007_900L, amount, 1_700_000_008_100L))
    }

    @Test
    fun `金额不同绝不算同一笔`() {
        assertFalse(AmountTimeDedup.isSameBill(amount, baseTime, amount + 1, baseTime))
    }

    @Test
    fun `时间相差超过一分钟不算同一笔`() {
        // v1.3.40：ADJACENT_SECONDS 从 1s 扩到 60s，覆盖消费 App 订单详情页跨源去重
        assertFalse(AmountTimeDedup.isSameBill(amount, baseTime, amount, baseTime + 120_000L))
    }

    @Test
    fun `备注不同不影响按金额时间判定`() {
        // 纯函数根本不接收备注——这正是用户要的「备注不确定也能判重」
        assertTrue(AmountTimeDedup.isSameBill(amount, baseTime, amount, baseTime))
    }

    @Test
    fun `金额为0或时间为0不判`() {
        assertFalse(AmountTimeDedup.isSameBill(0L, baseTime, 0L, baseTime))
        assertFalse(AmountTimeDedup.isSameBill(amount, 0L, amount, 0L))
    }

    @Test
    fun `当前候选缺字段不判`() {
        assertFalse(AmountTimeDedup.isSameBill(amount, baseTime, null, baseTime))
        assertFalse(AmountTimeDedup.isSameBill(amount, baseTime, amount, null))
    }

    @Test
    fun `查询窗口覆盖相邻秒`() {
        // v1.3.40：ADJACENT_SECONDS 扩到 60s，±60s = 120s 跨度
        val (start, end) = AmountTimeDedup.queryRange(baseTime)
        assertTrue(start <= baseTime && end >= baseTime)
        assertTrue(end - start == 120_000L)
    }

    @Test
    fun `同源窗口5秒跨源60秒`() {
        // v1.4.8（S-05）：同源两页时间字段一致，10 秒的差不应再被当同一笔。
        assertEquals(5L, AmountTimeDedup.windowFor(sameSource = true))
        assertEquals(60L, AmountTimeDedup.windowFor(sameSource = false))
        val tenSecondsLater = baseTime + 10_000L
        assertFalse(
            AmountTimeDedup.isSameBill(
                amount, baseTime, amount, tenSecondsLater,
                AmountTimeDedup.windowFor(sameSource = true)
            )
        )
        assertTrue(
            AmountTimeDedup.isSameBill(
                amount, baseTime, amount, tenSecondsLater,
                AmountTimeDedup.windowFor(sameSource = false)
            )
        )
    }
}
