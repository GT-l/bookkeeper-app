package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VisibleWindowPickerTest {

    private fun candidate(
        pkg: String,
        text: String,
        active: Boolean = false,
        focused: Boolean = false,
        layer: Int = 0
    ) = VisibleWindowPicker.Candidate(pkg, active, focused, text, layer)

    @Test
    fun `面板展开时优先选择带交易证据的应用窗口而不是桌面`() {
        val launcher = candidate(
            "com.miui.home",
            "天气 26°\n应用商店\n相机\n设置\n日历\n时钟\n音乐\n文件"
        )
        val payPage = candidate(
            "com.tencent.mm",
            "支付成功\n¥28.50\n商户全称\n瑞幸咖啡"
        )
        val picked = VisibleWindowPicker.pick(listOf(launcher, payPage))
        assertEquals("com.tencent.mm", picked?.packageName)
    }

    @Test
    fun `没有交易证据时 active 窗口优先`() {
        val other = candidate("com.example.other", "设置\n关于\n帮助")
        val active = candidate("com.example.app", "详情\n返回", active = true)
        val picked = VisibleWindowPicker.pick(listOf(other, active))
        assertEquals("com.example.app", picked?.packageName)
    }

    @Test
    fun `空文本候选一律淘汰`() {
        assertNull(
            VisibleWindowPicker.pick(
                listOf(
                    candidate("com.a", ""),
                    candidate("com.b", "   ")
                )
            )
        )
    }

    @Test
    fun `桌面包名即使文字更多也不会抢过带金额的页面`() {
        val launcher = candidate(
            "com.google.android.apps.nexuslauncher",
            (1..40).joinToString("\n") { "图标$it" }
        )
        val receipt = candidate("com.alipay", "交易成功\n金额 12.00 元")
        val picked = VisibleWindowPicker.pick(listOf(launcher, receipt))
        assertEquals("com.alipay", picked?.packageName)
    }

    @Test
    fun `focused 窗口在同等内容下胜出`() {
        val a = candidate("com.a", "订单详情\n金额 9.90", focused = false)
        val b = candidate("com.b", "订单详情\n金额 9.90", focused = true)
        val picked = VisibleWindowPicker.pick(listOf(a, b))
        assertEquals("com.b", picked?.packageName)
    }

    @Test
    fun `前台应用层级更高时，不会被后台残留的旧账单页抢走`() {
        val oldPaymentPage = candidate(
            "com.tencent.mm",
            "支付成功\n¥100.00\n收款方\n某商户",
            layer = 1
        )
        val currentPage = candidate(
            "com.taobao.taobao",
            "订单列表\n商品详情\n返回",
            layer = 3
        )
        val picked = VisibleWindowPicker.pick(listOf(oldPaymentPage, currentPage))
        assertEquals("com.taobao.taobao", picked?.packageName)
    }

    @Test
    fun `同一层级内交易证据优先`() {
        val plain = candidate("com.a", "页面标题\n一些说明文字", layer = 2)
        val receipt = candidate("com.b", "支付成功\n¥12.00", layer = 2)
        val picked = VisibleWindowPicker.pick(listOf(plain, receipt))
        assertEquals("com.b", picked?.packageName)
    }
}
