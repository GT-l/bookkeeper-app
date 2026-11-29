package com.azu.bookkeeper.automation.dedup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.27 同屏守卫单测。
 *
 * 重点验证「不误挡」：金额或商户缺失必须退出判重（否则退化成「同金额即重复」），
 * 以及窗口外必须放行（用户真的在同一家连买两次）。
 */
class SamePageGuardTest {

    private val now = 1_800_000_000_000L

    @Test
    fun `金额商户场景齐全才生成指纹`() {
        val sig = SamePageGuard.signature(2160L, "聚客互动", "WECHAT_MERCHANT_PAY")
        assertTrue(sig.contains("2160"))
        assertTrue(sig.contains("聚客互动"))
        assertTrue(sig.contains("WECHAT_MERCHANT_PAY"))
    }

    @Test
    fun `金额缺失不生成指纹`() {
        assertEquals("", SamePageGuard.signature(null, "聚客互动", "WECHAT_MERCHANT_PAY"))
        assertEquals("", SamePageGuard.signature(0L, "聚客互动", "WECHAT_MERCHANT_PAY"))
    }

    @Test
    fun `商户缺失或单字不生成指纹`() {
        assertEquals("", SamePageGuard.signature(2160L, "", "WECHAT_MERCHANT_PAY"))
        assertEquals("", SamePageGuard.signature(2160L, "付", "WECHAT_MERCHANT_PAY"))
    }

    @Test
    fun `商户名归一化后跨次扫描保持一致`() {
        // OCR 抖动常体现在空白数量上：归一化只收敛空白，不会改写文字
        val a = SamePageGuard.signature(2160L, "聚客互动  午餐", "WECHAT_MERCHANT_PAY")
        val b = SamePageGuard.signature(2160L, " 聚客互动 午餐 ", "WECHAT_MERCHANT_PAY")
        assertEquals(a, b)
    }

    @Test
    fun `窗口内判为同一笔`() {
        assertTrue(SamePageGuard.shouldBlock(now, now + 30_000L))
        assertTrue(SamePageGuard.shouldBlock(now, now + SamePageGuard.WINDOW_MS - 1))
    }

    @Test
    fun `超窗放行`() {
        assertFalse(SamePageGuard.shouldBlock(now, now + SamePageGuard.WINDOW_MS))
        assertFalse(SamePageGuard.shouldBlock(now, now + 60L * 60L * 1000L))
    }

    @Test
    fun `首次出现不判重`() {
        assertFalse(SamePageGuard.shouldBlock(null, now))
        assertFalse(SamePageGuard.shouldBlock(0L, now))
    }

    @Test
    fun `时钟回拨时按刚见过处理`() {
        // 手改系统时间 / 时区跳变都会让 elapsed 变负，此时不能放行，否则又能重复记账
        assertTrue(SamePageGuard.shouldBlock(now, now - 120_000L))
    }

    @Test
    fun `场景不同视为不同指纹`() {
        val pay = SamePageGuard.signature(2160L, "聚客互动", "WECHAT_MERCHANT_PAY")
        val transfer = SamePageGuard.signature(2160L, "聚客互动", "WECHAT_TRANSFER_OUT")
        assertTrue(pay != transfer)
    }
}
