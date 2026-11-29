package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.28 抖音订单页字段解析单测。
 *
 * 用户反馈原话：「订单页面要找实付，不能识别到一个数字就认为是价格」「备注也不对，
 * 没有找到正确的商品信息」。这里把两种错账形态钉死成回归用例。
 */
class DouyinOrderParserTest {

    private fun resolve(vararg lines: String) = DouyinOrderParser.resolve(lines.toList())

    @Test
    fun `标准订单页取到实付与商户`() {
        val r = resolve("订单详情", "实付 ¥23.00", "商家：麦当劳", "交易完成")
        assertEquals("23.00", r.amountRaw)
        assertEquals("麦当劳", r.merchant)
        assertTrue(r.hasAmount)
    }

    @Test
    fun `实付行里的件数不能被当成金额`() {
        // 旧实现取「第一个数字」，会把 2 记成 ¥2
        val r = resolve("订单详情", "实付 共2件 ¥19.90", "商家：瑞幸咖啡")
        assertEquals("19.90", r.amountRaw)
    }

    @Test
    fun `无货币符号时带小数的实付仍优先于件数`() {
        val r = resolve("订单详情", "实付金额 19.90", "共2件")
        assertEquals("19.90", r.amountRaw)
    }

    @Test
    fun `只有件数没有金额时宁可不补`() {
        val r = resolve("订单详情", "实付 共2件", "商家：某店")
        assertEquals("", r.amountRaw)
        assertFalse(r.hasAmount)
        assertTrue(r.needsReview)
    }

    @Test
    fun `订单号与数量都不当金额`() {
        val r = resolve("订单号 692345678901", "实付 2件", "交易完成")
        assertEquals("", r.amountRaw)
    }

    @Test
    fun `原价优惠运费不当实付`() {
        val r = resolve("原价 ¥99.00", "优惠 -¥5.00", "运费 ¥3.00", "实付 ¥19.90")
        assertEquals("19.90", r.amountRaw)
    }

    @Test
    fun `实付优先于合计`() {
        val r = resolve("订单详情", "合计 ¥99.00", "实付 ¥19.90")
        assertEquals("19.90", r.amountRaw)
    }

    @Test
    fun `没有实付标签时才用次优标签`() {
        val r = resolve("订单详情", "合计 ¥19.90")
        assertEquals("19.90", r.amountRaw)
    }

    @Test
    fun `实付独占一行时从下面找带货币符号的金额`() {
        // 真机日志：…|实付||郭郭 182**9233 号 —— 标签与值分行
        val r = resolve("订单详情", "实付", "¥19.90", "商家：瑞幸咖啡")
        assertEquals("19.90", r.amountRaw)
    }

    @Test
    fun `货币符号与数字被拆成多行时拼回小数金额`() {
        // 真机节点文本：交易完成|¥|17|.9|29|.8
        val r = resolve("订单详情", "实付", "¥", "17", ".9")
        assertEquals("17.9", r.amountRaw)
    }

    @Test
    fun `实付下面是收件人手机号时不取数字`() {
        val r = resolve("订单详情", "实付", "郭郭 182**9233 号", "共2件")
        assertEquals("", r.amountRaw)
    }

    @Test
    fun `商品说明同行取值`() {
        val r = resolve("订单详情", "商品说明：生椰拿铁（大杯）", "实付 ¥19.90")
        assertEquals("生椰拿铁（大杯）", r.goods)
        assertFalse(r.needsReview)
    }

    @Test
    fun `商品标签独占一行时取下一行`() {
        val r = resolve("订单详情", "商品名称", "厚乳拿铁", "实付 ¥19.90")
        assertEquals("厚乳拿铁", r.goods)
    }

    @Test
    fun `订单号件数按钮文案都不当商品`() {
        assertEquals("", DouyinOrderParser.findGoods(listOf("共2件")))
        assertEquals("", DouyinOrderParser.findGoods(listOf("订单号 692345678901")))
        assertEquals("", DouyinOrderParser.findGoods(listOf("商品说明：查看订单")))
        assertEquals("", DouyinOrderParser.findGoods(listOf("商品说明：共2件")))
    }

    @Test
    fun `店铺名不会被当成商品`() {
        val r = resolve("订单详情", "商家：麦当劳", "实付 ¥23.00")
        assertEquals("麦当劳", r.merchant)
        assertEquals("", r.goods)
        // 拿不到商品就标记待确认，不猜版式
        assertTrue(r.needsReview)
    }

    @Test
    fun `商品名里的数量尾巴被剥掉`() {
        val r = resolve("订单详情", "商品说明：生椰拿铁 ×2", "实付 ¥19.90")
        assertEquals("生椰拿铁", r.goods)
    }

    @Test
    fun `精炼后的文本带上商品说明标签`() {
        val refined = ScreenTextCollector.refine(PaymentScreenRecognizer.DOUYIN, 
            listOf(
                "订单详情", "商品说明：生椰拿铁（大杯）", "实付 ¥19.90",
                "商家：瑞幸咖啡", "交易完成"
            ).joinToString("\n")
        )
        assertTrue(refined.contains("金额：19.90"))
        assertTrue(refined.contains("商户：瑞幸咖啡"))
        assertTrue(refined.contains("商品说明：生椰拿铁（大杯）"))
    }

    @Test
    fun `件数混入实付行时精炼结果仍是真实金额`() {
        val refined = ScreenTextCollector.refine(PaymentScreenRecognizer.DOUYIN, 
            "订单详情\n实付 共2件 ¥19.90\n商家：瑞幸咖啡\n交易完成"
        )
        assertTrue(refined.contains("金额：19.90"))
        assertFalse(refined.contains("金额：2"))
    }

    @Test
    fun `收银台文本不被补标签`() {
        val raw = "确认支付\n实付 ¥23.00\n请选择支付方式"
        assertEquals(raw, ScreenTextCollector.refine(PaymentScreenRecognizer.DOUYIN, raw))
    }
}
