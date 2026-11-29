package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.ocr.OcrLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.26 · 受微信账单适配模块约束：
 * 工单样本 1~4 + 英文商户 + 黑名单 + 无坐标降级。
 */
class WechatBillParserTest {

    private fun line(text: String, cx: Int, top: Int, w: Int = 120): OcrLine =
        OcrLine(text = text, left = cx - w / 2, top = top, right = cx + w / 2, bottom = top + 40)

    @Test
    fun `样本1 有坐标时取LOGO下方居中标题行`() {
        // 页面宽约 1000，居中带以 cx=500 为中心
        val layout = listOf(
            line("喜茶", 500, 100),
            line("支付成功", 500, 200, 200),
            line("-¥28.00", 500, 300, 200),
            line("商品        芝士葡萄", 250, 400, 400),
            line("商户全称    深圳喜茶餐饮管理有限公司", 250, 460, 500),
            line("支付方式    招商银行储蓄卡(1234)", 250, 520, 500),
            line("交易单号    4200002", 250, 580, 400)
        )
        val text = layout.map { it.text }
        val r = WechatBillParser.resolve(text, layout)
        assertEquals("喜茶", r.name)
        assertEquals("深圳喜茶餐饮管理有限公司", r.fullName)
        assertEquals("招商银行储蓄卡(1234)", r.channel)
        assertEquals("centerBand", r.source)
        assertFalse(r.needsReview)
    }

    @Test
    fun `样本2 无坐标时金额下方取商户`() {
        val text = listOf("支付成功", "-¥15.00", "蜜雪冰城", "商户全称    蜜雪冰城股份有限公司", "支付方式    零钱")
        val r = WechatBillParser.resolve(text)
        assertEquals("蜜雪冰城", r.name)
    }

    @Test
    fun `样本3 上溯遇黑名单走标签兜底`() {
        val text = listOf("支付成功", "-¥99.00", "财付通", "商户全称    美团外卖")
        val r = WechatBillParser.resolve(text)
        assertEquals("美团外卖", r.name)
        assertFalse(r.needsReview)
    }

    @Test
    fun `样本4 居中行是状态词时继续向下`() {
        val layout = listOf(
            line("支付成功", 500, 100, 200),
            line("-¥42.00", 500, 200, 200),
            line("瑞幸咖啡", 500, 300)
        )
        val r = WechatBillParser.resolve(layout.map { it.text }, layout)
        assertEquals("瑞幸咖啡", r.name)
    }

    @Test
    fun `英文商户居中与拆行拼接`() {
        val single = listOf(line("Apple Store", 500, 100, 240), line("支付成功", 500, 200, 200), line("-¥6.00", 500, 300, 200))
        assertEquals("Apple Store", WechatBillParser.resolve(single.map { it.text }, single).name)

        val split = listOf(
            line("Apple Distribution International", 500, 100, 600),
            line("limited", 500, 150, 200),
            line("支付成功", 500, 200, 200),
            line("-¥6.00", 500, 300, 200)
        )
        assertEquals(
            "Apple Distribution International limited",
            WechatBillParser.resolve(split.map { it.text }, split).name
        )
    }

    @Test
    fun `任何路径都不把通道名或银行当商户`() {
        val text = listOf("支付成功", "-¥10.00", "财付通", "微信支付", "招商银行储蓄卡(1234)")
        val r = WechatBillParser.resolve(text)
        assertTrue(r.name.isEmpty())
        assertTrue(r.needsReview)
    }

    @Test
    fun `金额行识别支持负号与OCR乱码`() {
        assertTrue(WechatBillParser.isAmountLine("-¥21.60"))
        assertTrue(WechatBillParser.isAmountLine("¥21.60"))
        assertTrue(WechatBillParser.isAmountLine("一21.60"))
        assertTrue(WechatBillParser.isAmountLine("21.60"))
        assertFalse(WechatBillParser.isAmountLine("交易单号"))
    }
}
