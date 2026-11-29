package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.3.28 主动扫描包名回落单测。
 *
 * 核心场景：微信账单详情是自绘 WebView，`rootInActiveWindow` 返回 null，
 * 旧代码拿到空包名 → 白名单判 false → 整轮扫描被跳过，点账单毫无反应。
 */
class ScreenPollPolicyTest {

    private val now = 1_800_000_000_000L

    @Test
    fun `活动窗口有包名时优先使用`() {
        assertEquals(
            "com.tencent.mm",
            ScreenPollPolicy.resolvePackage(
                "com.tencent.mm", listOf("com.eg.android.AlipayGphone"), "", 0L, now
            )
        )
    }

    @Test
    fun `根节点为空时从其它窗口取包名`() {
        assertEquals(
            "com.tencent.mm:tools",
            ScreenPollPolicy.resolvePackage(
                "", listOf("", "com.tencent.mm:tools"), "", 0L, now
            )
        )
    }

    @Test
    fun `窗口也没有包名时回落到刚确认过的支付应用`() {
        assertEquals(
            "com.tencent.mm",
            ScreenPollPolicy.resolvePackage(
                "", emptyList(), "com.tencent.mm", now - 3_000L, now
            )
        )
    }

    @Test
    fun `回落超过 10 秒就失效`() {
        assertEquals(
            "",
            ScreenPollPolicy.resolvePackage(
                "", emptyList(), "com.tencent.mm", now - 11_000L, now
            )
        )
    }

    @Test
    fun `从来没有确认过包名时不回落`() {
        assertEquals("", ScreenPollPolicy.resolvePackage("", emptyList(), "", 0L, now))
    }

    @Test
    fun `时钟回拨仍按刚确认过处理`() {
        assertEquals(
            "com.tencent.mm",
            ScreenPollPolicy.resolvePackage("", emptyList(), "com.tencent.mm", now + 5_000L, now)
        )
    }

    @Test
    fun `空白包名不算有效`() {
        assertEquals(
            "com.tencent.mm",
            ScreenPollPolicy.resolvePackage("  ", listOf("com.tencent.mm"), "", 0L, now)
        )
    }
}
