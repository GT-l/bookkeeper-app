package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.3.32：视频时消息弹窗把下拉通知栏当支付页的回归单测。 */
class ForegroundShadeGuardTest {

    @Test
    fun `真机通知栏快照被跳过`() {
        val text = "10:10|少花点儿通知：|多闪通知：|网速 状态栏项目 35 KB/s|35.0|KB/S"
        assertTrue(ForegroundShadeGuard.shouldSkip(text))
    }

    @Test
    fun `状态栏加信号电量被跳过`() {
        val text = "10:10|中国广电，信号满格。|5G|电池 状态栏项目 剩余电量百分之83"
        assertTrue(ForegroundShadeGuard.shouldSkip(text))
    }

    @Test
    fun `真实账单页即使带状态栏也不跳过`() {
        val text = "Apple|-16.00|当前状态|支付成功|支付时间|2026年11月15日 00:00:07|" +
            "网速 状态栏项目 36 KB/s"
        assertFalse(ForegroundShadeGuard.shouldSkip(text))
        assertTrue(ForegroundShadeGuard.hasPaymentEvidence(text))
    }

    @Test
    fun `通知栏快照里类名不可信`() {
        val text = "10:11|少花点儿通知：|网速 状态栏项目 1 KB/s"
        assertEquals(
            "",
            ForegroundShadeGuard.classNameForRecognition(
                "com.tencent.mm.plugin.remittance.ui.RemittanceDetailUI", text
            )
        )
    }

    @Test
    fun `真实账单页保留类名`() {
        val cls = "com.tencent.mm.plugin.wallet_payresult.payresult.WalletPayResultUI"
        val text = "支付成功\n¥21.60\n商户全称 喜茶"
        assertEquals(cls, ForegroundShadeGuard.classNameForRecognition(cls, text))
    }

    @Test
    fun `SystemUI 包名不算支付前台`() {
        assertTrue(ForegroundShadeGuard.isSystemUiPackage("com.android.systemui"))
        assertTrue(ForegroundShadeGuard.isSystemUiPackage("com.oplus.systemui"))
        assertFalse(ForegroundShadeGuard.isSystemUiPackage("com.tencent.mm"))
    }

    @Test
    fun `空文本不误判`() {
        assertFalse(ForegroundShadeGuard.shouldSkip(""))
        assertFalse(ForegroundShadeGuard.hasShadeMarkers("支付成功"))
    }
}
