package com.azu.bookkeeper.automation.classify

import com.azu.bookkeeper.domain.model.Tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PurposeTagResolverTest {

    private val tags = listOf(
        Tag(tagId = 1L, bookId = 1L, name = "餐饮"),
        Tag(tagId = 2L, bookId = 1L, name = "瑞幸咖啡"),
        Tag(tagId = 3L, bookId = 1L, name = "咖啡"),
        Tag(tagId = 4L, bookId = 1L, name = "出差")
    )

    @Test
    fun `长标签优先于短标签`() {
        assertEquals(2L, PurposeTagResolver.match(tags, "商户：瑞幸咖啡 · 生椰拿铁")?.tagId)
    }

    @Test
    fun `标注明确选过的标签优先`() {
        assertEquals(4L, PurposeTagResolver.match(tags, "商户：瑞幸咖啡", "出差")?.tagId)
    }

    @Test
    fun `大小写与空白归一化`() {
        assertEquals(2L, PurposeTagResolver.match(tags, "  瑞幸咖啡  ", " 瑞幸咖啡 ")?.tagId)
    }

    @Test
    fun `没有命中返回 null`() {
        assertNull(PurposeTagResolver.match(tags, "支付成功 12.00"))
    }

    @Test
    fun `单字标签不参与包含匹配`() {
        val single = listOf(Tag(tagId = 9L, bookId = 1L, name = "餐"))
        assertNull(PurposeTagResolver.match(single, "餐费支付"))
    }

    @Test
    fun `标签名直接映射分类名`() {
        assertEquals(77L, PurposeTagResolver.categoryIdByName(" 咖啡 ", listOf(77L to "咖啡支出", 88L to "交通")))
        assertNull(PurposeTagResolver.categoryIdByName("未知", listOf(77L to "咖啡支出")))
    }

    // ---------- v1.5.6 文字双向优化 ----------

    @Test
    fun `双向匹配无词库时退化为单向仍命中长标签`() {
        assertEquals(2L, PurposeTagResolver.matchBidirectional(tags, "商户：瑞幸咖啡 · 生椰拿铁")?.tagId)
    }

    @Test
    fun `反向词库命中商品名也能认出用途`() {
        // 页面只写「生椰拿铁」，没有分类名「咖啡」；但用户标注时把「生椰拿铁」喂给了咖啡标签。
        val learned = mapOf("咖啡" to setOf("生椰拿铁", "拿铁"))
        assertEquals(3L, PurposeTagResolver.matchBidirectional(tags, "商品：生椰拿铁", learnedKeywords = learned)?.tagId)
    }

    @Test
    fun `反向词库优先于更长的无关标签`() {
        // 「出差」名更长但原文无关；用户喂给「咖啡」的词命中，应判咖啡。
        val learned = mapOf("咖啡" to setOf("生椰拿铁"))
        assertEquals(3L, PurposeTagResolver.matchBidirectional(tags, "瑞幸 生椰拿铁", learnedKeywords = learned)?.tagId)
    }

    @Test
    fun `本次标注明确选的用途最高优先`() {
        val learned = mapOf("咖啡" to setOf("生椰拿铁"))
        assertEquals(
            4L,
            PurposeTagResolver.matchBidirectional(
                tags, "瑞幸咖啡 生椰拿铁", "出差", learned
            )?.tagId
        )
    }

    @Test
    fun `双向匹配无任何命中返回 null`() {
        assertNull(PurposeTagResolver.matchBidirectional(tags, "支付成功 12.00"))
    }

    @Test
    fun `从标注行提取反向关键词去掉金额与噪声`() {
        val words = PurposeTagResolver.keywordsFromLine("-¥25.00 瑞幸咖啡 生椰拿铁 支付成功 20261216")
        assert(words.contains("瑞幸咖啡"))
        assert(words.contains("生椰拿铁"))
        assert(!words.contains("支付成功")) // UI 噪声词
        assert(words.none { it.all { c -> c.isDigit() } }) // 纯数字单号不当词
    }
}
