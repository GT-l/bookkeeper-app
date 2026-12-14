package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.5.4：刷视频刷到别人订单截图被自动记账的回归单测。 */
class DouyinVideoFeedGuardTest {

    private val pkg = PaymentScreenRecognizer.DOUYIN

    @Test
    fun `推荐流页面带别人订单截图也必须跳过`() {
        val text = listOf(
            "推荐", "关注", "同城", "朋友",
            "隔壁老王的订单", "实付 128.00", "订单号 6931881234567890123", "支付成功",
            "点赞", "评论", "转发", "不感兴趣"
        ).joinToString("\n")
        val decision = DouyinVideoFeedGuard.evaluate(pkg, text)
        assertTrue(decision.skip)
        // 冻结词表确实会把这段判成 SUCCESS——门禁必须在结构判据上先拦住
        assertEquals(PaymentScreen.SUCCESS, PaymentScreenRecognizer.classify(pkg, "", text).screen)
    }

    @Test
    fun `订单详情页有单笔凭据且无视频结构时放行`() {
        val text = listOf(
            "订单详情", "实付 ¥59.90", "订单号 6931881234567890123",
            "支付时间 2026-12-11 10:24", "收款方 某某小店", "待收货", "查看物流"
        ).joinToString("\n")
        assertFalse(DouyinVideoFeedGuard.shouldSkip(pkg, text))
    }

    @Test
    fun `只有控件文案成组出现也判视频页`() {
        val text = listOf("双击点赞", "评论区", "收藏", "转发给朋友", "进入直播间").joinToString("\n")
        assertTrue(DouyinVideoFeedGuard.shouldSkip(pkg, text))
    }

    @Test
    fun `非抖音包不拦`() {
        val text = listOf("推荐", "关注", "点赞", "评论", "实付 12.00").joinToString("\n")
        assertFalse(DouyinVideoFeedGuard.shouldSkip(PaymentScreenRecognizer.WECHAT, text))
    }

    @Test
    fun `单 tab 加单控件且带订单凭据时放行`() {
        // 弱信号档：有真实订单凭据时不能跳过，避免吞掉真账单
        val text = listOf("推荐", "点赞", "订单详情", "实付 ¥30.00").joinToString("\n")
        assertFalse(DouyinVideoFeedGuard.shouldSkip(pkg, text))
    }

    @Test
    fun `空文本不拦`() {
        assertFalse(DouyinVideoFeedGuard.shouldSkip(pkg, "   "))
    }
}
