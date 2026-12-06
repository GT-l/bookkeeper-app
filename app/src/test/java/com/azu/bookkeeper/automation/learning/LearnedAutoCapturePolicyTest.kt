package com.azu.bookkeeper.automation.learning

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnedAutoCapturePolicyTest {

    @Test
    fun `首次触发通过`() {
        assertTrue(LearnedAutoCapturePolicy.shouldTrigger(1_000L, 0L, 0L))
    }

    @Test
    fun `全局冷却期内不触发`() {
        val now = 10_000_000L
        assertFalse(
            LearnedAutoCapturePolicy.shouldTrigger(
                now,
                now - LearnedAutoCapturePolicy.GLOBAL_COOLDOWN_MS + 1,
                0L
            )
        )
    }

    @Test
    fun `同一笔内容冷却期内不触发`() {
        val now = 10_000_000L
        assertFalse(
            LearnedAutoCapturePolicy.shouldTrigger(
                now,
                0L,
                now - LearnedAutoCapturePolicy.SAME_ITEM_COOLDOWN_MS + 1
            )
        )
    }

    @Test
    fun `同一笔冷却结束后可以再次触发`() {
        val now = 10_000_000L
        assertTrue(
            LearnedAutoCapturePolicy.shouldTrigger(
                now,
                0L,
                now - LearnedAutoCapturePolicy.SAME_ITEM_COOLDOWN_MS
            )
        )
    }

    @Test
    fun `时钟回拨按刚发生过处理`() {
        assertFalse(LearnedAutoCapturePolicy.shouldTrigger(1_000L, 5_000L, 5_000L))
    }

    @Test
    fun `商户可用性过滤单字与UI文案`() {
        assertFalse(LearnedAutoCapturePolicy.isUsableMerchant(""))
        assertFalse(LearnedAutoCapturePolicy.isUsableMerchant("店"))
        assertFalse(LearnedAutoCapturePolicy.isUsableMerchant("支付"))
        assertFalse(LearnedAutoCapturePolicy.isUsableMerchant("12345"))
        assertTrue(LearnedAutoCapturePolicy.isUsableMerchant("瑞幸咖啡"))
    }
}
