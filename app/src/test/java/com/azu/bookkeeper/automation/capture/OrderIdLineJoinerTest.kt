package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.37：订单号「标签行 / 值行」分行归一化。
 *
 * 真机问题：抖音订单页 OCR / 节点把「订单编号」标签与单号值拆成相邻两行，
 * 严格闸门 [StrictOrderId.hasOrderId] 按行判定失败 → 整页被拦下不提交。
 */
class OrderIdLineJoinerTest {

    @Test
    fun `标签与值分行时拼成同一行并被严格闸门识别`() {
        val joined = OrderIdLineJoiner.join("订单编号\n2024120112345678\n实付 ¥19.90")
        assertTrue(joined.contains("订单编号 2024120112345678"))
        assertTrue(StrictOrderId.hasOrderId(joined))
    }

    @Test
    fun `交易单号与值之间隔空行也能拼接`() {
        val joined = OrderIdLineJoiner.join("交易单号：\n\n693012345678901\n支付成功")
        assertTrue(joined.contains("交易单号： 693012345678901"))
        assertTrue(StrictOrderId.hasOrderId(joined))
    }

    @Test
    fun `日期行不会被当成单号值拼接`() {
        val text = "订单号\n2024-12-01 12:34"
        assertEquals(text, OrderIdLineJoiner.join(text))
        assertFalse(StrictOrderId.hasOrderId(OrderIdLineJoiner.join(text)))
    }

    @Test
    fun `标签与值本就在同一行时保持原文`() {
        val text = "订单号：693012345678901"
        assertEquals(text, OrderIdLineJoiner.join(text))
        assertTrue(StrictOrderId.hasOrderId(text))
    }

    @Test
    fun `没有单号标签时原样返回`() {
        val text = "实付 ¥19.90\n商家：某某小店"
        assertEquals(text, OrderIdLineJoiner.join(text))
    }
}
