package com.azu.bookkeeper.automation.ocr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.27 页面装饰行过滤单测（借鉴 Umi-OCR「忽略区域」）。
 *
 * 两侧都要测：装饰行必须被排除，**真实商户名一个都不能误伤**——
 * 误伤会让商户变空，宁可多排除一行页脚，也不能把「喜茶」判成噪声。
 */
class PageChromeFilterTest {

    @Test
    fun `页脚署名与技术支持不是商户`() {
        assertTrue(PageChromeFilter.isChrome("财付通提供技术支持"))
        assertTrue(PageChromeFilter.isChrome("本服务由财付通提供"))
        assertTrue(PageChromeFilter.isChrome("版权所有 © 2026"))
        assertTrue(PageChromeFilter.isChrome("Powered by WeChat Pay"))
    }

    @Test
    fun `客服与投诉入口不是商户`() {
        assertTrue(PageChromeFilter.isChrome("联系客服"))
        assertTrue(PageChromeFilter.isChrome("投诉与建议"))
        assertTrue(PageChromeFilter.isChrome("意见反馈"))
    }

    @Test
    fun `营销位不是商户`() {
        assertTrue(PageChromeFilter.isChrome("立减金已抵扣 ¥0.50"))
        assertTrue(PageChromeFilter.isChrome("满 30 减 5 可用"))
        assertTrue(PageChromeFilter.isChrome("积分兑换"))
        assertTrue(PageChromeFilter.isChrome("立即领取"))
    }

    @Test
    fun `小程序引流与条款不是商户`() {
        assertTrue(PageChromeFilter.isChrome("长按识别小程序码"))
        assertTrue(PageChromeFilter.isChrome("关注公众号"))
        assertTrue(PageChromeFilter.isChrome("用户协议"))
        assertTrue(PageChromeFilter.isChrome("Privacy Policy"))
    }

    @Test
    fun `真实商户名不能被误伤`() {
        listOf(
            "喜茶", "蜜雪冰城", "Apple Store", "星巴克(国贸店)",
            "深圳喜茶餐饮管理有限公司", "美团外卖", "中国石化", "滴滴出行",
            // 「满」字招牌不能因为满减规则被误伤（没有「减」）
            "满记甜品",
            // 含「银行」的商户在商户层由通道黑名单单独判定，这里不能顺手误杀
            "招商银行信用卡"
        ).forEach { name ->
            assertFalse("被误判为装饰行：$name", PageChromeFilter.isChrome(name))
        }
    }

    @Test
    fun `空文本不算装饰行`() {
        assertFalse(PageChromeFilter.isChrome(""))
        assertFalse(PageChromeFilter.isChrome("   "))
    }

    @Test
    fun `大小写与全角不影响判定`() {
        assertTrue(PageChromeFilter.isChrome("ALL RIGHTS RESERVED"))
        assertTrue(PageChromeFilter.isChrome("隐私政策"))
    }
}
