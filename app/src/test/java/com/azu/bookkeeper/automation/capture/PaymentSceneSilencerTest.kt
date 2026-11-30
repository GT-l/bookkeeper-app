package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.3.34：支付现场静默（密码 / 付款码 / 收银台闭眼）的回归单测。 */
class PaymentSceneSilencerTest {

    @Test
    fun `支付密码输入页被静默`() {
        assertTrue(PaymentSceneSilencer.shouldSilence("微信支付\n请输入支付密码\n6位支付密码"))
    }

    @Test
    fun `付款码页被静默`() {
        assertTrue(PaymentSceneSilencer.shouldSilence("付款码\n向商家付款\n向右滑动展示"))
    }

    @Test
    fun `收银台确认页被静默`() {
        assertTrue(PaymentSceneSilencer.shouldSilence("收银台\n确认支付\n选择付款方式"))
    }

    @Test
    fun `支付成功页不被静默`() {
        assertFalse(PaymentSceneSilencer.shouldSilence("支付成功\n¥21.60\n商户全称 喜茶"))
    }

    @Test
    fun `转账成功页不被静默`() {
        assertFalse(PaymentSceneSilencer.shouldSilence("转账成功\n已存入对方零钱\n¥100.00"))
    }

    @Test
    fun `账单详情带实付不被静默`() {
        assertFalse(PaymentSceneSilencer.shouldSilence("账单详情\n当前状态 支付成功\n交易单号 4200001234\n实付 ¥30.00"))
    }

    @Test
    fun `收银台文案带支付成功时不静默`() {
        // 完成态优先：避免把已经付完、只是还残留「确认支付」按钮的成功页吞掉
        assertFalse(PaymentSceneSilencer.shouldSilence("支付成功\n确认支付\n¥50.00"))
    }

    @Test
    fun `普通消费记录不被静默`() {
        assertFalse(PaymentSceneSilencer.shouldSilence("消费记录\n喜茶\n-21.60"))
    }

    @Test
    fun `空文本不处理`() {
        assertFalse(PaymentSceneSilencer.shouldSilence(""))
    }
}
