package com.azu.bookkeeper.automation.dedup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** v1.6.0：支付宝「支付页 / 成功页 / 账单页」同一单只记一笔的会话判据。 */
class PaymentOrderSessionTest {

    private val alipay = "com.eg.android.AlipayGphone"
    private val t0 = 1_800_000_000_000L

    @Before
    fun setUp() {
        PaymentOrderSession.reset()
    }

    @Test
    fun `付款App识别只认支付宝微信云闪付`() {
        assertTrue(PaymentOrderSession.isPaymentApp(alipay))
        assertTrue(PaymentOrderSession.isPaymentApp("com.tencent.mm:tools"))
        assertTrue(PaymentOrderSession.isPaymentApp("com.unionpay"))
        assertFalse(PaymentOrderSession.isPaymentApp("com.sankuai.meituan"))
        assertFalse(PaymentOrderSession.isPaymentApp(""))
    }

    @Test
    fun `同一会话内同金额后续页面被拦截`() {
        PaymentOrderSession.onEntry(alipay, t0)
        PaymentOrderSession.markSubmitted(alipay, "25.00", t0 + 1_000L)
        // 成功页提交后 3 分钟用户点开账单详情页：旧 12s 静默期已过，这里仍拦
        assertTrue(PaymentOrderSession.shouldBlockSameOrder(alipay, "25.00", t0 + 181_000L))
        // 元字符串与分字符串口径一致
        assertTrue(PaymentOrderSession.shouldBlockSameOrder(alipay, "2500", t0 + 181_000L))
    }

    @Test
    fun `金额不同不拦截`() {
        PaymentOrderSession.onEntry(alipay, t0)
        PaymentOrderSession.markSubmitted(alipay, "25.00", t0 + 1_000L)
        assertFalse(PaymentOrderSession.shouldBlockSameOrder(alipay, "26.00", t0 + 5_000L))
    }

    @Test
    fun `新一轮收银台出现后同金额新订单放行`() {
        PaymentOrderSession.onEntry(alipay, t0)
        PaymentOrderSession.markSubmitted(alipay, "2.00", t0 + 1_000L)
        // 用户又扫一次码付款：看到收银台，起点更新
        PaymentOrderSession.onEntry(alipay, t0 + 300_000L)
        assertFalse(PaymentOrderSession.shouldBlockSameOrder(alipay, "2.00", t0 + 305_000L))
    }

    @Test
    fun `超过会话窗口后不再拦截`() {
        PaymentOrderSession.onEntry(alipay, t0)
        PaymentOrderSession.markSubmitted(alipay, "25.00", t0 + 1_000L)
        assertFalse(
            PaymentOrderSession.shouldBlockSameOrder(
                alipay, "25.00", t0 + PaymentOrderSession.SESSION_WINDOW_MS + 2_000L
            )
        )
    }

    @Test
    fun `金额缺失不拦截避免误伤`() {
        PaymentOrderSession.onEntry(alipay, t0)
        PaymentOrderSession.markSubmitted(alipay, "25.00", t0 + 1_000L)
        assertFalse(PaymentOrderSession.shouldBlockSameOrder(alipay, "", t0 + 2_000L))
    }

    @Test
    fun `不同App互不影响`() {
        PaymentOrderSession.onEntry(alipay, t0)
        PaymentOrderSession.markSubmitted(alipay, "25.00", t0 + 1_000L)
        assertFalse(PaymentOrderSession.shouldBlockSameOrder("com.tencent.mm", "25.00", t0 + 2_000L))
    }
}
