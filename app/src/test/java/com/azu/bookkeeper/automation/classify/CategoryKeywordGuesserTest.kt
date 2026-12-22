package com.azu.bookkeeper.automation.classify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v1.6.2：打车订单落「其他支出」回归用例。
 *
 * 自动识屏（CaptureCoordinator）以前只看 categoryId>0 的规则，种子通用词
 * （滴滴 / 高德 / 美团…）categoryId=0 不参与分类，导致打车订单直落默认分类。
 * 现在与手动识屏共用 [CategoryKeywordGuesser]。
 */
class CategoryKeywordGuesserTest {

    @Test
    fun `滴滴出行订单归交通`() {
        assertEquals("交通", CategoryKeywordGuesser.guess("滴滴出行 · 快车")?.categoryKeyword)
    }

    @Test
    fun `高德打车订单归交通`() {
        assertEquals("交通", CategoryKeywordGuesser.guess("高德打车\n行程已完成\n¥32.50")?.categoryKeyword)
    }

    @Test
    fun `花小猪订单归交通`() {
        assertEquals("交通", CategoryKeywordGuesser.guess("花小猪打车 · 一口价")?.categoryKeyword)
    }

    @Test
    fun `外卖订单仍归餐饮`() {
        assertEquals("餐饮", CategoryKeywordGuesser.guess("美团外卖 · 麦当劳")?.categoryKeyword)
    }

    @Test
    fun `无关键词不强行归类`() {
        assertNull(CategoryKeywordGuesser.guess("个人转账\n¥100.00"))
    }

    @Test
    fun `按用户现有分类名匹配分类 id`() {
        val categories = listOf(10L to "餐饮", 11L to "交通", 12L to "其他支出")
        assertEquals(11L, CategoryKeywordGuesser.matchCategoryId("滴滴出行", categories))
        assertNull(CategoryKeywordGuesser.matchCategoryId("个人转账", categories))
    }
}
