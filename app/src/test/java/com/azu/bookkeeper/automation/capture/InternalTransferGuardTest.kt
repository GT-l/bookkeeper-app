package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.7.10：零钱提现 / 充值 / 零钱通·余额宝划转页面硬门禁回归。
 *
 * 真机问题：提现帧只读到「提现 + 到账银行卡 + 金额」时，冻结词表的 WITHDRAW_HINTS 命中不了，
 * 页面被当普通交易页，金额带负号即为支出 —— 一笔提现 2722.40 被记成支出，总支出翻倍。
 */
class InternalTransferGuardTest {

    private val wechat = "com.tencent.mm"
    private val alipay = "com.eg.android.AlipayGphone"

    @Test
    fun `微信提现页只读到提现与到账银行卡也必须拦住`() {
        val text = listOf("提现", "2,722.40", "到账银行卡 中国银行(1234)", "2026年10月2日 13:03:05")
            .joinToString("\n")
        assertTrue(InternalTransferGuard.shouldSkipAutoRecord(wechat, text))
    }

    @Test
    fun `微信零钱提现成功页必须拦住`() {
        val text = listOf("零钱提现", "-¥2,722.40", "提现单号 1000050001202610020000001", "已到账银行卡")
            .joinToString("\n")
        assertTrue(InternalTransferGuard.shouldSkipAutoRecord(wechat, text))
    }

    @Test
    fun `零钱充值页必须拦住`() {
        assertTrue(InternalTransferGuard.shouldSkipAutoRecord(wechat, "零钱充值\n¥500.00\n支付方式 银行卡"))
    }

    @Test
    fun `零钱明细流水列表必须拦住`() {
        val text = listOf("零钱明细", "-2,722.40", "零钱提现", "2026年10月2日 13:03:05").joinToString("\n")
        assertTrue(InternalTransferGuard.shouldSkipAutoRecord(wechat, text))
    }

    @Test
    fun `支付宝余额宝转入必须拦住`() {
        assertTrue(InternalTransferGuard.shouldSkipAutoRecord(alipay, "余额宝转入\n¥1,000.00\n已成功"))
    }

    @Test
    fun `节点读屏把提现拆行仍能拦住`() {
        assertTrue(InternalTransferGuard.shouldSkipAutoRecord(wechat, "提 现 成 功\n¥100.00"))
    }

    @Test
    fun `普通微信支付成功页不被误伤`() {
        val text = listOf("支付成功", "¥21.60", "商户全称 喜茶", "支付方式 零钱", "交易单号 123456789")
            .joinToString("\n")
        assertFalse(InternalTransferGuard.shouldSkipAutoRecord(wechat, text))
    }

    @Test
    fun `余额宝当支付方式时不拦`() {
        val text = listOf("支付成功", "¥20.00", "商户全称 便利店", "支付方式 余额宝").joinToString("\n")
        assertFalse(InternalTransferGuard.shouldSkipAutoRecord(alipay, text))
    }

    @Test
    fun `提现规则说明文案不拦`() {
        assertFalse(InternalTransferGuard.shouldSkipAutoRecord(wechat, "提现规则\n单笔上限 5 万元"))
    }

    @Test
    fun `其它App的提现收入不被误伤`() {
        val text = listOf("提现成功", "¥30.00", "到账银行卡 微信零钱").joinToString("\n")
        assertFalse(InternalTransferGuard.shouldSkipAutoRecord("com.xunmeng.pinduoduo", text))
    }

    @Test
    fun `空文本不误判`() {
        assertFalse(InternalTransferGuard.shouldSkipAutoRecord(wechat, ""))
        assertFalse(InternalTransferGuard.shouldSkipAutoRecord(wechat, "  \n\t "))
    }
}
