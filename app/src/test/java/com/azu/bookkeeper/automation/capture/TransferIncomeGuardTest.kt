package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v1.5.8：转账 / 收款方向结构判据。重点守住
 * 「支付宝收款页 = INCOME」且不破坏「转账转出页 = 不覆盖（原判 EXPENSE）」。
 */
class TransferIncomeGuardTest {

    @Test
    fun `支付宝收款成功页判收入`() {
        val text = listOf("转账成功", "¥88.00", "收款成功", "已存入余额").joinToString("\n")
        assertEquals(BillDirection.INCOME, TransferIncomeGuard.direction(text))
    }

    @Test
    fun `支付宝收款页带付款方判收入`() {
        val text = listOf("转账成功", "¥200.00", "付款方 张三", "已存入余额").joinToString("\n")
        assertEquals(BillDirection.INCOME, TransferIncomeGuard.direction(text))
    }

    @Test
    fun `收到转账节点拆行也判收入`() {
        val text = listOf("转账成功", "¥50.00", "收到转账", "已存入零钱").joinToString("\n")
        assertEquals(BillDirection.INCOME, TransferIncomeGuard.direction(text))
    }

    @Test
    fun `转账转出页不覆盖保持原支出判据`() {
        // 既有冻结文件用例同款：收款方：小李 = 我把钱转给对方，必须维持 EXPENSE
        val text = listOf("转账成功", "¥66.00", "收款方：小李", "交易单号 20261128").joinToString("\n")
        assertNull(TransferIncomeGuard.direction(text))
    }

    @Test
    fun `对方已收款转出页不覆盖`() {
        val text = listOf("转账成功", "¥100.00", "对方已收款").joinToString("\n")
        assertNull(TransferIncomeGuard.direction(text))
    }

    @Test
    fun `双方视角共存不猜测交回原逻辑`() {
        // 转账详情页会同时列收款方与付款方，无法据此定方向
        val text = listOf("转账详情", "收款成功", "收款方 李四", "付款方 张三", "¥30.00").joinToString("\n")
        assertNull(TransferIncomeGuard.direction(text))
    }

    @Test
    fun `普通商户付款页显式判支出不误判收入`() {
        val text = listOf("支付成功", "¥25.00", "收款方 某商户").joinToString("\n")
        assertEquals(BillDirection.EXPENSE, TransferIncomeGuard.direction(text))
    }

    @Test
    fun `消费明细含入账金额仍判支出`() {
        // v1.5.8 把「入账金额」当收入词，信用卡消费明细会被判成收入；v1.5.9 已移除并否决
        val text = listOf("信用卡消费", "入账金额 ¥58.00", "商户 某超市", "交易时间 2026-12-19").joinToString("\n")
        assertEquals(BillDirection.EXPENSE, TransferIncomeGuard.direction(text))
    }

    @Test
    fun `支付成功页带付款方字段仍判支出`() {
        val text = listOf("支付成功", "¥68.00", "付款方 张三", "收款方 某餐厅").joinToString("\n")
        assertEquals(BillDirection.EXPENSE, TransferIncomeGuard.direction(text))
    }

    @Test
    fun `带收款提醒的通知不能把消费通知判成收入`() {
        val text = listOf("微信支付", "消费成功 ¥32.50", "收款提醒：已发送收款方").joinToString("\n")
        assertEquals(BillDirection.EXPENSE, TransferIncomeGuard.direction(text))
    }

    @Test
    fun `到账金额与付款方字段不再单独构成收入凭据`() {
        val text = listOf("账单详情", "¥120.00", "到账金额 ¥120.00", "付款方 本人").joinToString("\n")
        assertNull(TransferIncomeGuard.direction(text))
    }

    @Test
    fun `提现充值划转不覆盖方向`() {
        // 自有账户搬家交回原识别器判 NEUTRAL，这里不越权
        assertNull(TransferIncomeGuard.direction("余额宝转入成功 ¥100.00"))
        assertNull(TransferIncomeGuard.direction("零钱提现成功 ¥50.00"))
        assertNull(TransferIncomeGuard.direction("零钱充值成功 ¥20.00 已存入零钱"))
    }

    @Test
    fun `退款到账页不归转账收入处理`() {
        val text = listOf("转账成功", "退款成功", "¥80.00", "已存入余额").joinToString("\n")
        assertNull(TransferIncomeGuard.direction(text))
    }

    @Test
    fun `空白文本返回null`() {
        assertNull(TransferIncomeGuard.direction(""))
        assertNull(TransferIncomeGuard.direction("   \n "))
    }
}
