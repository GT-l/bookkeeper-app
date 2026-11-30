package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.3.31 P1-1：订单号必须「标签 + 长数字」，列表页与仅标题不算。 */
class StrictOrderIdTest {

    @Test
    fun `标签加长数字命中`() {
        assertTrue(StrictOrderId.hasOrderId("订单号：693012345678901\n实付 ¥19.90"))
        assertTrue(StrictOrderId.hasOrderId("交易单号 4200001234567890"))
    }

    @Test
    fun `仅有订单标题不算`() {
        assertFalse(StrictOrderId.hasOrderId("订单"))
        assertFalse(StrictOrderId.hasOrderId("订单详情\n商品：杯子"))
    }

    @Test
    fun `标签后只有价格不算单号`() {
        assertFalse(StrictOrderId.hasOrderId("订单号 ¥19.90"))
    }

    @Test
    fun `列表页即使带单号字样也不算`() {
        assertFalse(StrictOrderId.hasOrderId("全部账单\n订单号 693012345678901"))
        assertFalse(StrictOrderId.hasOrderId("订单列表\n交易单号 4200001234567890"))
    }

    @Test
    fun `短数字不算单号`() {
        assertFalse(StrictOrderId.hasOrderId("单号 12345"))
    }
}
