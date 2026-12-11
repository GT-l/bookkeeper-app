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
}
