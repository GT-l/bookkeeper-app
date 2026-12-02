package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.4.2+：退款页面否定门禁回归测试。
 *
 * 这些文本的关键点是「同时含收入词和退款词」——冻结词表会因为它们含
 * 「已到账 / 已存入零钱」而判 INCOME，门禁必须在方向转换为 BillType 前拦住。
 */
class RefundPageGuardTest {

    @Test
    fun `微信退款成功页含已到账必须拦住`() {
        val text = listOf(
            "退款成功", "退款金额 ¥100.00", "已到账", "原支付方式 零钱", "微信支付"
        ).joinToString("\n")
        assertTrue(RefundPageGuard.isRefundPage(text))
        assertTrue(RefundPageGuard.shouldSkipAutoRecord(text))
    }

    @Test
    fun `已退款加已存入零钱组合必须拦住`() {
        val text = listOf("已退款", "¥88.00", "已存入零钱", "退款详情").joinToString("\n")
        assertTrue(RefundPageGuard.isRefundPage(text))
    }

    @Test
    fun `退款到账变体必须拦住`() {
        assertTrue(RefundPageGuard.isRefundPage("退款到账\n¥12.00"))
        assertTrue(RefundPageGuard.isRefundPage("退款已到账 ¥12.00"))
        assertTrue(RefundPageGuard.isRefundPage("已到账的退款 ¥12.00"))
    }

    @Test
    fun `原路退回与退回余额变体必须拦住`() {
        assertTrue(RefundPageGuard.isRefundPage("已原路退回 ¥50.00"))
        assertTrue(RefundPageGuard.isRefundPage("退款完成，原路退回"))
        assertTrue(RefundPageGuard.isRefundPage("退回余额 ¥50.00 已到账"))
    }

    @Test
    fun `支付宝退款页必须拦住`() {
        val text = listOf("退款成功", "¥30.00", "已退回余额宝", "退款详情").joinToString("\n")
        assertTrue(RefundPageGuard.isRefundPage(text))
    }

    @Test
    fun `退款中间态同样不自动记账`() {
        assertTrue(RefundPageGuard.isRefundPage("退款中 ¥30.00"))
        assertTrue(RefundPageGuard.isRefundPage("退款申请已提交"))
        assertTrue(RefundPageGuard.isRefundPage("待退款 ¥30.00"))
    }

    @Test
    fun `退款词被节点读屏拆行仍能识别`() {
        assertTrue(RefundPageGuard.isRefundPage("退款 成功\n¥30.00"))
        assertTrue(RefundPageGuard.isRefundPage("原路\n退回 ¥30.00"))
    }

    @Test
    fun `真实二维码收款页不被误伤`() {
        val text = listOf("二维码收款", "收款成功", "¥100.00", "已到账").joinToString("\n")
        assertFalse(RefundPageGuard.isRefundPage(text))
    }

    @Test
    fun `普通收款成功页不被误伤`() {
        val text = listOf("收款成功", "已存入零钱", "¥50.00", "收款方 张三").joinToString("\n")
        assertFalse(RefundPageGuard.isRefundPage(text))
    }

    @Test
    fun `普通支付成功页不被误伤`() {
        val text = listOf("支付成功", "¥21.60", "商户全称 喜茶", "交易单号 123456789").joinToString("\n")
        assertFalse(RefundPageGuard.isRefundPage(text))
    }

    @Test
    fun `页面提到支持退款不是退款页`() {
        val text = listOf("支付成功", "¥99.00", "七天无理由退款", "商户全称 某店").joinToString("\n")
        assertFalse(RefundPageGuard.isRefundPage(text))
    }

    @Test
    fun `空文本与纯空白不误判`() {
        assertFalse(RefundPageGuard.isRefundPage(""))
        assertFalse(RefundPageGuard.isRefundPage("  \n\t  "))
    }

    @Test
    fun `退款详情里出现原收款方不会被收款词放过`() {
        // 收款详情页会引用原收款方，COLLECT_UI_HINTS 刻意不含「收款方」
        val text = listOf("退款成功", "¥100.00", "收款方 某商户", "已到账").joinToString("\n")
        assertTrue(RefundPageGuard.isRefundPage(text))
    }
}
