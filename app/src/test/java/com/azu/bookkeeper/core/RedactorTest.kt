package com.azu.bookkeeper.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Redactor 脱敏纯函数单元测试。
 * 覆盖金额 / 手机号 / 银行卡号 / 密码行过滤 / 商户保留 / 混合字段 / 多行。
 */
class RedactorTest {

    @Test
    fun `金额脱敏 保留货币符号与元`() {
        assertEquals("¥**", Redactor.redact("¥12.34"))
        assertEquals("支付了 ** 元", Redactor.redact("支付了 12.34 元"))
    }

    @Test
    fun `手机号脱敏 11位保留前3后4`() {
        assertEquals("138****5678", Redactor.redact("13812345678"))
    }

    @Test
    fun `银行卡号脱敏 16位以上保留前3后4`() {
        assertEquals("622" + "*".repeat(9) + "7890", Redactor.redact("6222021234567890"))
    }

    @Test
    fun `密码行整行过滤 多行时该行消失`() {
        assertEquals("", Redactor.redact("密码=123456"))
        assertEquals(
            "商户 喜茶\n支付了 ** 元",
            Redactor.redactAll("商户 喜茶\n密码=123456\n支付了 12.34 元")
        )
    }

    @Test
    fun `商户名保留原文`() {
        assertEquals("商户全称 喜茶", Redactor.redact("商户全称 喜茶"))
    }

    @Test
    fun `多个敏感字段混合一行脱敏`() {
        assertEquals(
            "支付了 ** 元 138****5678",
            Redactor.redact("支付了 12.34 元 13812345678")
        )
    }

    @Test
    fun `redactAll 过滤空行并逐行脱敏`() {
        assertEquals(
            "¥**\n138****5678",
            Redactor.redactAll("¥12.34\n\n13812345678\n")
        )
    }
}
