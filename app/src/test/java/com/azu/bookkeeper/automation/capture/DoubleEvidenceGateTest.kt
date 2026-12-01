package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D3：双证据闸门。记账铁律——单证据绝不自动记账；无证据直接丢弃；不猜金额。 */
class DoubleEvidenceGateTest {

    @Test
    fun `只有金额一类证据时需要确认`() {
        val verdict = DoubleEvidenceGate.evaluate("¥19.90")
        assertEquals(DoubleEvidenceGate.Decision.NEEDS_CONFIRM, verdict.decision)
        assertEquals(setOf(PaymentEvidence.KIND_AMOUNT), verdict.kinds)
        assertFalse(DoubleEvidenceGate.allowsAuto("¥19.90"))
    }

    @Test
    fun `成功词加金额两类证据允许自动`() {
        val verdict = DoubleEvidenceGate.evaluate("支付成功\n实付 ¥19.90")
        assertEquals(DoubleEvidenceGate.Decision.ALLOW_AUTO, verdict.decision)
        assertEquals(
            setOf(PaymentEvidence.KIND_SUCCESS_WORD, PaymentEvidence.KIND_AMOUNT),
            verdict.kinds
        )
        assertTrue(verdict.keywords.contains("支付成功"))
        assertTrue(DoubleEvidenceGate.allowsAuto("支付成功\n实付 ¥19.90"))
    }

    @Test
    fun `严格单号加金额两类证据允许自动`() {
        val verdict = DoubleEvidenceGate.evaluate("订单号：693012345678901\n实付 ¥19.90")
        assertEquals(DoubleEvidenceGate.Decision.ALLOW_AUTO, verdict.decision)
        assertEquals(
            setOf(PaymentEvidence.KIND_ORDER_ID, PaymentEvidence.KIND_AMOUNT),
            verdict.kinds
        )
        assertTrue(verdict.keywords.contains("订单号"))
    }

    @Test
    fun `没有任何证据直接丢弃`() {
        val verdict = DoubleEvidenceGate.evaluate("欢迎光临\n天气不错 123")
        assertEquals(DoubleEvidenceGate.Decision.DISCARD, verdict.decision)
        assertTrue(verdict.kinds.isEmpty())
        assertTrue(verdict.keywords.isEmpty())
    }

    @Test
    fun `同类多个成功词仍只算一类`() {
        // 两个成功词都属于 SUCCESS_WORD，不能被误当成两类证据而放行
        val verdict = DoubleEvidenceGate.evaluate("支付成功 付款成功")
        assertEquals(DoubleEvidenceGate.Decision.NEEDS_CONFIRM, verdict.decision)
        assertEquals(setOf(PaymentEvidence.KIND_SUCCESS_WORD), verdict.kinds)
        assertEquals(1, verdict.kinds.size)
        assertTrue(verdict.keywords.contains("支付成功"))
        assertTrue(verdict.keywords.contains("付款成功"))
    }

    @Test
    fun `商户标签加金额两类证据允许自动`() {
        val verdict = DoubleEvidenceGate.evaluate("商户：张三\n¥19.90")
        assertEquals(DoubleEvidenceGate.Decision.ALLOW_AUTO, verdict.decision)
        assertEquals(
            setOf(PaymentEvidence.KIND_MERCHANT_LABEL, PaymentEvidence.KIND_AMOUNT),
            verdict.kinds
        )
        assertTrue(verdict.keywords.contains("商户："))
    }

    @Test
    fun `空白文本直接丢弃且不留下关键词`() {
        val verdict = DoubleEvidenceGate.evaluate("   \n\t ")
        assertEquals(DoubleEvidenceGate.Decision.DISCARD, verdict.decision)
        assertTrue(verdict.kinds.isEmpty())
        assertTrue(verdict.keywords.isEmpty())
    }

    @Test
    fun `关键词只留命中词不包含整屏原文`() {
        val text = "支付成功 实付 ¥19.90 商户：张三"
        val verdict = DoubleEvidenceGate.evaluate(text)
        assertEquals(DoubleEvidenceGate.Decision.ALLOW_AUTO, verdict.decision)
        assertTrue(verdict.keywords.isNotEmpty())
        assertTrue(verdict.keywords.all { it != text && text.contains(it) })
        assertTrue(verdict.keywords.none { it.contains("\n") })
    }
}
