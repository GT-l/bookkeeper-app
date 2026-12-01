package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.37：微信转账 / 收款结果页的支付凭据口径。
 *
 * 真机问题：微信自绘 / WebView 的转账·收款结果页只写「转账成功 / 已收钱 / 已存入零钱」
 * + 金额，既没有「账单详情」也没有「交易单号」。旧 [PaymentEvidence.PAY_EVIDENCE]
 * 一条都不命中 → D2 状态机 [PaymentEvidence.hasEvidence] 恒为 false → 停在 IDLE →
 * [PaymentSceneArbiter] 永不武装 → 整页不识别（「无法识别微信转账和收款」）。
 */
class PaymentEvidenceTest {

    @Test
    fun `微信收款结果页具备支付凭据`() {
        assertTrue(PaymentEvidence.hasEvidence("已收钱\n¥100.00\n已存入零钱"))
    }

    @Test
    fun `微信转账结果页具备支付凭据`() {
        assertTrue(PaymentEvidence.hasEvidence("转账成功\n¥100.00\n已存入对方零钱"))
    }

    @Test
    fun `收款结果页按成功词与金额两类证据放行自动记账`() {
        val verdict = DoubleEvidenceGate.evaluate("已收钱\n¥100.00\n已存入零钱")
        assertTrue(verdict.kinds.contains(PaymentEvidence.KIND_SUCCESS_WORD))
        assertTrue(verdict.kinds.contains(PaymentEvidence.KIND_AMOUNT))
        assertEquals(DoubleEvidenceGate.Decision.ALLOW_AUTO, verdict.decision)
    }

    @Test
    fun `转账成功页能把 D2 状态机从 IDLE 推到 ARMED`() {
        val page = "转账成功\n¥100.00\n已存入对方零钱"
        assertTrue(PaymentEvidence.hasEvidence(page))
        val next = PaymentSceneArbiter.next(
            PaymentSceneArbiter.SceneState.IDLE,
            PaymentSceneArbiter.Event.FRAME(PaymentScreenRecognizer.WECHAT, true, 1_000L, "s1"),
            1_000L
        )
        assertEquals(PaymentSceneArbiter.SceneState.ARMED, next)
    }

    @Test
    fun `广告页营销文案不是支付凭据`() {
        assertFalse(PaymentEvidence.hasEvidence("限时秒杀 立即支付 待支付"))
    }
}
