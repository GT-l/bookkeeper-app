package com.azu.bookkeeper.automation.dedup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

/** v1.3.31 P0-1：静默期金额统一到「分」口径。 */
class MoneyKeyTest {

    @Test
    fun `带符号和千分位的金额归一到分`() {
        assertEquals(2160L, MoneyKey.fenOf("实付 ¥21.60 元") ?: -1L)
        assertEquals(2160L, MoneyKey.fenOf("-21.60") ?: -1L)
        assertEquals("2160", MoneyKey.keyOf("¥21.60"))
    }

    @Test
    fun `元字符串与分字符串比较一致`() {
        // 同一笔金额在两条链路上分别是元字符串与分字符串，不应被判成两笔
        assertTrue(MoneyKey.sameAmount("21.60", "2160"))
        assertTrue(MoneyKey.sameAmount("¥21.6", "21.60 元"))
    }

    @Test
    fun `金额不同的另一笔照常放行`() {
        assertFalse(MoneyKey.sameAmount("2160", "4990"))
    }

    @Test
    fun `证据不足时保守判为同一笔`() {
        assertTrue(MoneyKey.sameAmount("", "2160"))
        assertTrue(MoneyKey.sameAmount("无法解析", "2160"))
    }

    @Test
    fun `没有金额时不生成静默键`() {
        assertEquals("", MoneyKey.keyOf("支付成功 暂无金额"))
        assertNull(MoneyKey.fenOf(""))
    }
}
