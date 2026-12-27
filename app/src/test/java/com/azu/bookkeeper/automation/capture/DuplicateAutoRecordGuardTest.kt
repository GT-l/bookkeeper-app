package com.azu.bookkeeper.automation.capture

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.7.10：页面没有交易时间时的同页重复自动入账冷却。
 *
 * 真机问题：同一个 66.00 红包在 13:18:35 与 13:22:04 各自动入账一次——
 * 红包页不写交易时间，billTime 落成识屏时刻，订单键每次都不同。
 */
class DuplicateAutoRecordGuardTest {

    @After
    fun tearDown() = DuplicateAutoRecordGuard.resetForTest()

    @Test
    fun `同一页面三分钟后再入账被冷却拦住`() {
        val key = DuplicateAutoRecordGuard.key("com.tencent.mm", 6600L, "微信红包 · 张三")
        assertNotNull(key)
        val first = 1_000_000L
        DuplicateAutoRecordGuard.markRecorded(key, first)
        assertTrue(DuplicateAutoRecordGuard.shouldSkip(key, first + 210_000L))
    }

    @Test
    fun `冷却窗过期后允许再次入账`() {
        val key = DuplicateAutoRecordGuard.key("com.tencent.mm", 6600L, "微信红包 · 李四")
        val first = 2_000_000L
        DuplicateAutoRecordGuard.markRecorded(key, first)
        assertFalse(
            DuplicateAutoRecordGuard.shouldSkip(key, first + DuplicateAutoRecordGuard.COOLDOWN_MS + 1L)
        )
    }

    @Test
    fun `金额不同或备注不同的页面互不影响`() {
        val key = DuplicateAutoRecordGuard.key("com.tencent.mm", 6600L, "微信红包 · 张三")
        val now = 3_000_000L
        DuplicateAutoRecordGuard.markRecorded(key, now)
        assertFalse(
            DuplicateAutoRecordGuard.shouldSkip(
                DuplicateAutoRecordGuard.key("com.tencent.mm", 8800L, "微信红包 · 张三"), now + 1000L
            )
        )
        assertFalse(
            DuplicateAutoRecordGuard.shouldSkip(
                DuplicateAutoRecordGuard.key("com.tencent.mm", 6600L, "微信红包 · 王五"), now + 1000L
            )
        )
    }

    @Test
    fun `备注为空或金额无效时不启用冷却`() {
        assertNull(DuplicateAutoRecordGuard.key("com.tencent.mm", 6600L, "  "))
        assertNull(DuplicateAutoRecordGuard.key("com.tencent.mm", 0L, "微信红包 · 张三"))
        assertFalse(DuplicateAutoRecordGuard.shouldSkip(null, 4_000_000L))
    }

    @Test
    fun `展示备注里的空白差异归一成同一键`() {
        val a = DuplicateAutoRecordGuard.key("com.tencent.mm", 6600L, "微信红包 · 张三")
        val b = DuplicateAutoRecordGuard.key("com.tencent.mm", 6600L, "微信红包·张三 ")
        assertNotNull(a)
        assertTrue(a == b)
    }
}
