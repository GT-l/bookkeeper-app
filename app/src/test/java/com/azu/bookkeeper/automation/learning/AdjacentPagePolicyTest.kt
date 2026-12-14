package com.azu.bookkeeper.automation.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.5.4：当前页 + 上级页联合判定与内容匹配率。 */
class AdjacentPagePolicyTest {

    private val pkg = "com.ss.android.ugc.aweme"

    @Test
    fun `联合键区分同一当前页的不同上级页`() {
        val current = AdjacentPagePolicy.currentHash(pkg, "新订单\n待支付\n¥20.00")
        val parentA = AdjacentPagePolicy.currentHash(pkg, "我的订单\n全部订单")
        val parentB = AdjacentPagePolicy.currentHash(pkg, "商品详情\n立即购买")
        val ka = AdjacentPagePolicy.jointHash(parentA, current)
        val kb = AdjacentPagePolicy.jointHash(parentB, current)
        assertTrue(ka != kb)
        assertTrue(ka != current)
    }

    @Test
    fun `上级页为空退化为当前页指纹`() {
        val current = AdjacentPagePolicy.currentHash(pkg, "新订单\n¥20.00")
        assertEquals(current, AdjacentPagePolicy.jointHash("", current))
    }

    @Test
    fun `联合键稳定可复现`() {
        val parent = AdjacentPagePolicy.currentHash(pkg, "A 页")
        val current = AdjacentPagePolicy.currentHash(pkg, "B 页")
        assertEquals(
            AdjacentPagePolicy.jointHash(parent, current),
            AdjacentPagePolicy.jointHash(parent, current)
        )
    }

    @Test
    fun `大部分内容行匹配时通过`() {
        val sample = "支付成功\n¥21.60\n某某便利店\n交易时间 2026-12-07 10:00"
        val current = "支付成功\n¥88.00\n某某便利店\n交易时间 2026-12-08 11:00"
        val ratio = AdjacentPagePolicy.contentMatchRatio(sample, current)
        assertTrue(ratio >= AdjacentPagePolicy.MIN_CONTENT_MATCH)
    }

    @Test
    fun `换了一页内容时匹配率不足`() {
        val sample = "支付成功\n¥21.60\n某某便利店"
        val current = "订单列表\n星巴克\n瑞幸咖啡\n全家便利店"
        val ratio = AdjacentPagePolicy.contentMatchRatio(sample, current)
        assertTrue(ratio < AdjacentPagePolicy.MIN_CONTENT_MATCH)
    }

    @Test
    fun `空样本不因内容匹配否决`() {
        assertEquals(1f, AdjacentPagePolicy.contentMatchRatio("", "任意页面"), 0.0001f)
    }

    @Test
    fun `启动自动判定三项都要满足`() {
        val current = AdjacentPagePolicy.currentHash(pkg, "新订单")
        assertTrue(AdjacentPagePolicy.shouldAutoStart(true, current, 0.7f))
        assertFalse(AdjacentPagePolicy.shouldAutoStart(false, current, 0.7f))
        assertFalse(AdjacentPagePolicy.shouldAutoStart(true, "", 0.7f))
        assertFalse(AdjacentPagePolicy.shouldAutoStart(true, current, 0.5f))
    }

    @Test
    fun `跟踪器记录上级页并对同一屏去重`() {
        AdjacentPageTracker.clear()
        val now = 1_800_000_000_000L
        val parent = AdjacentPageTracker.observe(pkg, "我的订单\n全部订单", now)
        assertEquals("", parent)
        val child = "新订单\n待支付\n¥20.00"
        val gotParent = AdjacentPageTracker.observe(pkg, child, now + 2_000L)
        assertTrue(gotParent.isNotBlank())
        // 同一屏重复轮询不覆盖上级页
        assertEquals(gotParent, AdjacentPageTracker.observe(pkg, child, now + 4_000L))
        assertEquals(gotParent, AdjacentPageTracker.parentHash(pkg, child, now + 6_000L))
        AdjacentPageTracker.clear()
    }

    @Test
    fun `上级页超时后退化为单页判定`() {
        AdjacentPageTracker.clear()
        val now = 1_800_000_000_000L
        AdjacentPageTracker.observe(pkg, "我的订单", now)
        val child = "新订单\n¥20.00"
        val stale = AdjacentPageTracker.observe(pkg, child, now + AdjacentPagePolicy.PARENT_TTL_MS + 1L)
        assertEquals("", stale)
        AdjacentPageTracker.clear()
    }
}
