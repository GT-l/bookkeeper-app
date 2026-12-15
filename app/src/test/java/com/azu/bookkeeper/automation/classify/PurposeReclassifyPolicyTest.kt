package com.azu.bookkeeper.automation.classify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** v1.5.5：其他支出自动分类纯函数单测。 */
class PurposeReclassifyPolicyTest {

    private val food = PurposeReclassifyPolicy.CategoryRef(1L, "餐饮")
    private val transport = PurposeReclassifyPolicy.CategoryRef(2L, "交通")
    private val shopping = PurposeReclassifyPolicy.CategoryRef(3L, "购物")
    private val other = PurposeReclassifyPolicy.CategoryRef(9L, "其他支出")
    private val categories = listOf(food, transport, shopping, other)

    @Test
    fun `merchantKey 取备注的商户前缀并归一化`() {
        assertEquals("瑞幸咖啡", PurposeReclassifyPolicy.merchantKey("瑞幸咖啡 · 拿铁"))
        assertEquals("瑞幸咖啡", PurposeReclassifyPolicy.merchantKey("  瑞幸咖啡  "))
        assertEquals("麦当劳", PurposeReclassifyPolicy.merchantKey("麦当劳·套餐"))
        assertEquals("", PurposeReclassifyPolicy.merchantKey("   "))
    }

    @Test
    fun `buildHistory 选同商户出现次数最多的有效分类`() {
        val map = PurposeReclassifyPolicy.buildHistory(
            samples = listOf(
                PurposeReclassifyPolicy.HistorySample("瑞幸咖啡 · 拿铁", 1L),
                PurposeReclassifyPolicy.HistorySample("瑞幸咖啡 · 美式", 1L),
                PurposeReclassifyPolicy.HistorySample("瑞幸咖啡 · 轻乳茶", 2L),
                PurposeReclassifyPolicy.HistorySample("滴滴 · 快车", 2L),
                PurposeReclassifyPolicy.HistorySample("无名 · x", 9L)
            ),
            validCategoryIds = setOf(1L, 2L)
        )
        assertEquals(1L, map["瑞幸咖啡"])
        assertEquals(2L, map["滴滴"])
        assertNull(map["无名"])
    }

    @Test
    fun `页面标注的用途优先级最高`() {
        val result = PurposeReclassifyPolicy.suggest(
            remark = "瑞幸咖啡 · 拿铁",
            rawText = "支付成功 18.00",
            pageCategory = PurposeReclassifyPolicy.CategoryRef(3L, "购物"),
            history = mapOf("瑞幸咖啡" to 1L),
            categories = categories,
            rules = listOf(PurposeReclassifyPolicy.RuleRef("瑞幸", 2L)),
            excludedCategoryIds = setOf(9L)
        )
        assertEquals(3L, result?.categoryId)
        assertEquals(PurposeReclassifyPolicy.REASON_PAGE, result?.reason)
    }

    @Test
    fun `历史同类优先于关键词规则和分类名`() {
        val result = PurposeReclassifyPolicy.suggest(
            remark = "瑞幸咖啡 · 拿铁",
            rawText = "餐饮",
            pageCategory = null,
            history = mapOf("瑞幸咖啡" to 1L),
            categories = categories,
            rules = listOf(PurposeReclassifyPolicy.RuleRef("瑞幸", 2L, priority = 100)),
            excludedCategoryIds = setOf(9L)
        )
        assertEquals(1L, result?.categoryId)
        assertEquals(PurposeReclassifyPolicy.REASON_HISTORY, result?.reason)
    }

    @Test
    fun `历史商户键包含在文本里也能命中`() {
        val result = PurposeReclassifyPolicy.suggest(
            remark = "美团外卖订单",
            rawText = "",
            pageCategory = null,
            history = mapOf("美团" to 1L, "美团外卖" to 2L),
            categories = categories,
            rules = emptyList(),
            excludedCategoryIds = setOf(9L)
        )
        // 更长的历史键优先
        assertEquals(2L, result?.categoryId)
        assertEquals(PurposeReclassifyPolicy.REASON_HISTORY, result?.reason)
    }

    @Test
    fun `规则按优先级命中`() {
        val result = PurposeReclassifyPolicy.suggest(
            remark = "滴滴出行",
            rawText = "快车 23.5",
            pageCategory = null,
            history = emptyMap(),
            categories = categories,
            rules = listOf(
                PurposeReclassifyPolicy.RuleRef("出行", 1L, priority = 10),
                PurposeReclassifyPolicy.RuleRef("滴滴", 2L, priority = 80)
            ),
            excludedCategoryIds = setOf(9L)
        )
        assertEquals(2L, result?.categoryId)
        assertEquals(PurposeReclassifyPolicy.REASON_RULE, result?.reason)
    }

    @Test
    fun `分类名称出现在文本里时取最长分类名`() {
        val result = PurposeReclassifyPolicy.suggest(
            remark = "北京交通卡充值",
            rawText = "交通卡",
            pageCategory = null,
            history = emptyMap(),
            categories = categories,
            rules = emptyList(),
            excludedCategoryIds = setOf(9L)
        )
        assertEquals(2L, result?.categoryId)
        assertEquals(PurposeReclassifyPolicy.REASON_NAME, result?.reason)
    }

    @Test
    fun `当前分类与无效分类不会被建议`() {
        val result = PurposeReclassifyPolicy.suggest(
            remark = "其他支出",
            rawText = "其他支出",
            pageCategory = PurposeReclassifyPolicy.CategoryRef(9L, "其他支出"),
            history = mapOf("其他支出" to 9L),
            categories = categories,
            rules = listOf(PurposeReclassifyPolicy.RuleRef("其他", 9L)),
            excludedCategoryIds = setOf(9L)
        )
        assertNull(result)
    }

    @Test
    fun `什么都匹配不到返回 null`() {
        val result = PurposeReclassifyPolicy.suggest(
            remark = "某某小店",
            rawText = "支付成功 12.00",
            pageCategory = null,
            history = emptyMap(),
            categories = categories,
            rules = emptyList(),
            excludedCategoryIds = setOf(9L)
        )
        assertNull(result)
    }
}
