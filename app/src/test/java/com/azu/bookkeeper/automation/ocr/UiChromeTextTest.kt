package com.azu.bookkeeper.automation.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.29 真机日志回归单测。
 *
 * 证据（realme RMX3888，2026-11-29 10:28，v1.3.28）：
 * merchant=账单已存在 / 仍记该笔 / 了解商品详情> / 秒杀 / 目发起群收款 都成功自动入账了。
 * 这里把这些「非商户文案」钉死成回归用例，同时保证真实商户名不被误伤。
 */
class UiChromeTextTest {

    @Test
    fun `日志里的提示与按钮文案都不是商户`() {
        listOf(
            "账单已存在",
            "仍记该笔",
            "重复账单不计入统计",
            "了解商品详情>",
            "目发起群收款",
            "秒杀",
            "打开团购详情,按钮",
            "查看全部券码,按钮",
            "联系商家,按钮",
            "园已签收 北沙河西三路恒大城7号院1号详情",
            "使用中：位置信息。",
            "限时省92.21元",
            "券后价",
            "新人价",
            "已存入零钱,按钮"
        ).forEach { line ->
            assertTrue("被当成商户：$line", UiChromeText.isUiChrome(line))
        }
    }

    @Test
    fun `真实商户名不能被误伤`() {
        listOf(
            "腾訊WorkBuddy", "Apple", "Apple Store", "森度SinDo", "嘉淘优选",
            "麦当劳", "喜茶", "蜜雪冰城", "瑞幸咖啡", "聚客互动",
            "Apple Distribution International", "中国石化", "滴滴出行"
        ).forEach { name ->
            assertFalse("被误判为 UI 文案：$name", UiChromeText.isUiChrome(name))
        }
    }

    @Test
    fun `全部账单列表页被判为列表页`() {
        val log = "账单已存在|10:28|全部账单|X|腾訊WorkBuddy|-10.00"
        assertTrue(UiChromeText.isBillListPage(log))
        // 「支付方式 / 支付成功」这类弱词在列表页也可能出现，不能因此放行
        assertTrue(UiChromeText.isBillListPage("全部账单\n支付方式 零钱\nApple -16.00\n支付成功"))
        assertTrue(UiChromeText.isBillListPage("购物支出|仍记该笔|重复账单不计入统计|-416.00|Apple"))
    }

    @Test
    fun `列表页标题出现在单笔详情里时不误拦`() {
        val detail = "全部账单\n当前状态：支付成功\n支付时间 2026-11-29 10:28\n" +
            "商户全称 腾訊WorkBuddy\n-10.00"
        assertFalse(UiChromeText.isBillListPage(detail))
    }

    @Test
    fun `收银台与支付成功页不是列表页`() {
        assertFalse(UiChromeText.isBillListPage("确认支付\n实付 ¥23.00\n请选择支付方式"))
        assertFalse(UiChromeText.isBillListPage("支付成功\n-21.60\n聚客互动"))
    }

    @Test
    fun `促销价行被识别`() {
        assertTrue(UiChromeText.isPromoPriceLine("秒杀 57.8"))
        assertTrue(UiChromeText.isPromoPriceLine("限时省92.21元"))
        assertTrue(UiChromeText.isPromoPriceLine("券后价 2.99"))
        assertTrue(UiChromeText.isPromoPriceLine("包已签收 清华东路"))
        assertFalse(UiChromeText.isPromoPriceLine("实付 ¥19.90"))
    }

    @Test
    fun `收银台缓存只认明确支付标签`() {
        assertEquals(
            "19.90",
            UiChromeText.paymentAmountFrom(listOf("秒杀 57.8", "实付 ¥19.90", "共2件"))
        )
        assertEquals(
            "19.90",
            UiChromeText.paymentAmountFrom(listOf("应付 19.90", "限时省92.21元"))
        )
    }

    @Test
    fun `促销数字不会被缓存成金额`() {
        assertNull(UiChromeText.paymentAmountFrom(listOf("秒杀 57.8", "限时省92.21元", "券后价 2.99")))
        assertNull(UiChromeText.paymentAmountFrom(listOf("实付 共2件")))
        assertNull(UiChromeText.paymentAmountFrom(listOf("¥49.90")))
    }
}
