package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

import com.azu.bookkeeper.automation.capture.PaymentSceneArbiter.ARMED_TIMEOUT_MS
import com.azu.bookkeeper.automation.capture.PaymentSceneArbiter.COOLDOWN_MS
import com.azu.bookkeeper.automation.capture.PaymentSceneArbiter.EvidenceCounter
import com.azu.bookkeeper.automation.capture.PaymentSceneArbiter.EvidenceSnapshot
import com.azu.bookkeeper.automation.capture.PaymentSceneArbiter.Event
import com.azu.bookkeeper.automation.capture.PaymentSceneArbiter.SceneMemory
import com.azu.bookkeeper.automation.capture.PaymentSceneArbiter.SceneState
import com.azu.bookkeeper.automation.capture.PaymentSceneArbiter.Transition

/** D1 状态机的 JVM 回归单测：全部为纯函数断言，不依赖 Android / Hilt。 */
class PaymentSceneArbiterTest {

    companion object {
        private const val WECHAT = "com.tencent.mm"
        private const val ALIPAY = "com.eg.android.AlipayGphone"
        private const val GAME = "com.foo.game"
        private const val SESSION = "session-1"
        private const val T0 = 1_000L
    }

    private fun frame(
        packageName: String = WECHAT,
        hasEvidence: Boolean = true,
        timestampMs: Long = T0,
        sessionId: String = SESSION
    ): Event.FRAME = Event.FRAME(packageName, hasEvidence, timestampMs, sessionId)

    /** EvidenceCounter 接受的是 Frame（不是 Event.FRAME），两者字段相同但类型不同。 */
    private fun sceneFrame(
        packageName: String = WECHAT,
        hasEvidence: Boolean = true,
        timestampMs: Long = T0,
        sessionId: String = SESSION
    ) = PaymentSceneArbiter.Frame(packageName, hasEvidence, timestampMs, sessionId)

    private fun step(
        state: SceneState,
        memory: SceneMemory,
        event: Event,
        nowMs: Long,
        sensitivity: PaymentSceneArbiter.Sensitivity = PaymentSceneArbiter.Sensitivity.BALANCED
    ): Transition = PaymentSceneArbiter.reduce(state, memory, event, nowMs, sensitivity)

    /** 通过用户触发进入 ARMED，后续用例再喂帧。 */
    private fun armed(nowMs: Long = T0): Transition =
        step(SceneState.IDLE, SceneMemory.EMPTY, Event.USER_TRIGGERED, nowMs)

    @Test
    fun `广告页秒杀与立即支付不是支付证据不进CAPTURING`() {
        // 「立即支付 / 限时秒杀」是 ENTRY / 营销文案，调用方按 PaymentEvidence 口径填 false。
        var t = step(
            SceneState.IDLE, SceneMemory.EMPTY,
            frame(hasEvidence = false, timestampMs = T0), T0
        )
        assertEquals(SceneState.IDLE, t.state)
        t = step(t.state, t.memory, frame(hasEvidence = false, timestampMs = T0 + 1_000), T0 + 1_000)
        assertEquals(SceneState.IDLE, t.state)
    }

    @Test
    fun `非白名单游戏弹窗即使带证据也保持IDLE`() {
        val t = step(
            SceneState.IDLE, SceneMemory.EMPTY,
            frame(packageName = GAME, hasEvidence = true), T0
        )
        assertEquals(SceneState.IDLE, t.state)
        // 三参 next 形态同样受白名单硬闸约束。
        assertEquals(
            SceneState.IDLE,
            PaymentSceneArbiter.next(SceneState.IDLE, frame(packageName = GAME), T0)
        )
    }

    @Test
    fun `通知在90秒内可武装`() {
        val now = T0 + 90_000L
        val t = step(
            SceneState.IDLE, SceneMemory.EMPTY,
            Event.NOTIFICATION_ARRIVED(T0, "notify-1"), now
        )
        assertEquals(SceneState.ARMED, t.state)
        assertEquals(now, t.memory.armedAtMs)
    }

    @Test
    fun `通知超过90秒不武装`() {
        val now = T0 + 90_001L
        val t = step(
            SceneState.IDLE, SceneMemory.EMPTY,
            Event.NOTIFICATION_ARRIVED(T0, "notify-1"), now
        )
        assertEquals(SceneState.IDLE, t.state)
    }

    @Test
    fun `两帧间隔不足800毫秒不进CAPTURING`() {
        var t = armed(T0)
        assertEquals(SceneState.ARMED, t.state)
        t = step(t.state, t.memory, frame(timestampMs = T0), T0)
        t = step(t.state, t.memory, frame(timestampMs = T0 + 799), T0 + 799)
        assertEquals(SceneState.ARMED, t.state)
        assertEquals(1, t.memory.evidence.consecutiveEvidenceFrames)
    }

    @Test
    fun `同包同会话间隔800毫秒的两帧进入CAPTURING`() {
        var t = armed(T0)
        t = step(t.state, t.memory, frame(timestampMs = T0), T0)
        assertEquals(SceneState.ARMED, t.state)
        t = step(t.state, t.memory, frame(timestampMs = T0 + 800), T0 + 800)
        assertEquals(SceneState.CAPTURING, t.state)
        assertEquals(2, t.memory.evidence.consecutiveEvidenceFrames)
    }

    @Test
    fun `提交后进入COOLDOWN并记录截止时间`() {
        var t = armed(T0)
        t = step(t.state, t.memory, frame(timestampMs = T0), T0)
        t = step(t.state, t.memory, frame(timestampMs = T0 + 800), T0 + 800)
        assertEquals(SceneState.CAPTURING, t.state)
        val submitAt = T0 + 1_000L
        t = step(t.state, t.memory, Event.SUBMITTED, submitAt)
        assertEquals(SceneState.COOLDOWN, t.state)
        assertEquals(submitAt + COOLDOWN_MS, t.memory.cooldownUntilMs)
    }

    @Test
    fun `COOLDOWN内旧证据不能升级`() {
        val now = T0 + 2_000L
        val mem = SceneMemory(cooldownUntilMs = now + COOLDOWN_MS)
        val t = step(SceneState.COOLDOWN, mem, frame(timestampMs = now + 100), now + 100)
        assertEquals(SceneState.COOLDOWN, t.state)
        assertEquals(
            SceneState.COOLDOWN,
            PaymentSceneArbiter.next(SceneState.COOLDOWN, frame(timestampMs = now + 100), now + 100, memory = mem)
        )
    }

    @Test
    fun `COOLDOWN结束后回ARMED且必须重新累计两帧`() {
        val expireAt = T0 + COOLDOWN_MS
        var t = step(
            SceneState.COOLDOWN,
            SceneMemory(cooldownUntilMs = expireAt),
            Event.TICK(expireAt + 1), expireAt + 1
        )
        assertEquals(SceneState.ARMED, t.state)
        assertEquals(0, t.memory.evidence.consecutiveEvidenceFrames)

        // 冷却后第一帧只武装、不捕获；第二帧才允许升级。
        t = step(t.state, t.memory, frame(timestampMs = expireAt + 1), expireAt + 1)
        assertEquals(SceneState.ARMED, t.state)
        t = step(t.state, t.memory, frame(timestampMs = expireAt + 801), expireAt + 801)
        assertEquals(SceneState.CAPTURING, t.state)
    }

    @Test
    fun `包名离开立即回到IDLE`() {
        assertEquals(
            SceneState.IDLE,
            step(SceneState.CAPTURING, SceneMemory.EMPTY, Event.PACKAGE_LEFT, T0).state
        )
        assertEquals(
            SceneState.IDLE,
            step(SceneState.ARMED, SceneMemory.EMPTY, Event.PACKAGE_LEFT, T0).state
        )
        assertEquals(
            SceneState.IDLE,
            step(SceneState.COOLDOWN, SceneMemory.EMPTY, Event.PACKAGE_LEFT, T0).state
        )
    }

    @Test
    fun `CAPTURING连续两帧无证据退回ARMED`() {
        val mem = SceneMemory(armedAtMs = T0, lastEvidenceAtMs = T0)
        var t = step(SceneState.CAPTURING, mem, Event.NO_EVIDENCE_FRAMES(1), T0 + 1_000)
        assertEquals(SceneState.CAPTURING, t.state)
        t = step(t.state, t.memory, Event.NO_EVIDENCE_FRAMES(2), T0 + 2_000)
        assertEquals(SceneState.ARMED, t.state)
        assertEquals(0, t.memory.evidence.consecutiveEvidenceFrames)
    }

    @Test
    fun `严格模式页面证据不能从IDLE主动升级`() {
        var t = step(
            SceneState.IDLE, SceneMemory.EMPTY,
            frame(timestampMs = T0), T0, PaymentSceneArbiter.Sensitivity.STRICT
        )
        assertEquals(SceneState.IDLE, t.state)
        // STRICT 仍接受用户主动触发。
        t = step(SceneState.IDLE, SceneMemory.EMPTY, Event.USER_TRIGGERED, T0, PaymentSceneArbiter.Sensitivity.STRICT)
        assertEquals(SceneState.ARMED, t.state)
    }

    @Test
    fun `宽松模式仍需包名白名单`() {
        val denied = step(
            SceneState.IDLE, SceneMemory.EMPTY,
            frame(packageName = GAME), T0, PaymentSceneArbiter.Sensitivity.LOOSE
        )
        assertEquals(SceneState.IDLE, denied.state)
        val allowed = step(
            SceneState.IDLE, SceneMemory.EMPTY,
            frame(), T0, PaymentSceneArbiter.Sensitivity.LOOSE
        )
        assertEquals(SceneState.CAPTURING, allowed.state)
    }

    @Test
    fun `ARMED超过120秒无证据回IDLE`() {
        val mem = SceneMemory(armedAtMs = T0, lastEvidenceAtMs = T0)
        val alive = step(
            SceneState.ARMED, mem,
            Event.TICK(T0 + ARMED_TIMEOUT_MS - 1), T0 + ARMED_TIMEOUT_MS - 1
        )
        assertEquals(SceneState.ARMED, alive.state)
        val dead = step(
            SceneState.ARMED, mem,
            Event.TICK(T0 + ARMED_TIMEOUT_MS), T0 + ARMED_TIMEOUT_MS
        )
        assertEquals(SceneState.IDLE, dead.state)
        // v1.4.8（C-01）：超时后证据累计必须归零，避免下一轮沿用上一会话的帧数。
        assertEquals(0, dead.memory.evidence.consecutiveEvidenceFrames)
    }

    @Test
    fun `不同会话的两帧不累计`() {
        var t = armed(T0)
        t = step(t.state, t.memory, frame(timestampMs = T0, sessionId = "s1"), T0)
        t = step(t.state, t.memory, frame(timestampMs = T0 + 800, sessionId = "s2"), T0 + 800)
        assertEquals(SceneState.ARMED, t.state)
        assertEquals(1, t.memory.evidence.consecutiveEvidenceFrames)
    }

    @Test
    fun `不同包名的两帧不累计`() {
        var t = armed(T0)
        t = step(t.state, t.memory, frame(timestampMs = T0), T0)
        t = step(t.state, t.memory, frame(packageName = ALIPAY, timestampMs = T0 + 800), T0 + 800)
        assertEquals(SceneState.ARMED, t.state)
        assertEquals(1, t.memory.evidence.consecutiveEvidenceFrames)
    }

    @Test
    fun `用户取消与会话失效都立即回IDLE`() {
        assertEquals(
            SceneState.IDLE,
            step(SceneState.CAPTURING, SceneMemory.EMPTY, Event.USER_CANCELLED, T0).state
        )
        assertEquals(
            SceneState.IDLE,
            step(SceneState.CAPTURING, SceneMemory.EMPTY, Event.SESSION_EXPIRED, T0).state
        )
    }

    @Test
    fun `EvidenceCounter不修改传入快照且到2封顶`() {
        val previous = EvidenceSnapshot(1, T0, WECHAT, SESSION)
        val next = EvidenceCounter.onFrame(previous, sceneFrame(timestampMs = T0 + 800))
        assertEquals(1, previous.consecutiveEvidenceFrames)
        assertEquals(2, next.consecutiveEvidenceFrames)
        assertEquals(T0, next.firstEvidenceAtMs)

        val capped = EvidenceCounter.onFrame(next, sceneFrame(timestampMs = T0 + 1_600))
        assertEquals(2, capped.consecutiveEvidenceFrames)
        // v1.4.8（S-03）：保持 2 的分支也要刷新时间基准，避免 gapOk 恒为 true。
        assertEquals(T0 + 1_600, capped.firstEvidenceAtMs)
    }

    @Test
    fun `无证据帧会把证据累计清零`() {
        val previous = EvidenceSnapshot(1, T0, WECHAT, SESSION)
        val next = EvidenceCounter.onFrame(previous, sceneFrame(hasEvidence = false, timestampMs = T0 + 100))
        assertEquals(0, next.consecutiveEvidenceFrames)
        assertEquals("", next.lastSessionId)
    }

    @Test
    fun `公共支付证据可区分完成态与订单金额类别`() {
        val kinds = PaymentEvidence.evidenceKinds(
            "支付成功\n交易单号 4200001234\n实付 ¥30.00\n商户全称 喜茶"
        )
        assertTrue(kinds.contains(PaymentEvidence.KIND_SUCCESS_WORD))
        assertTrue(kinds.contains(PaymentEvidence.KIND_ORDER_ID))
        assertTrue(kinds.contains(PaymentEvidence.KIND_AMOUNT))
        assertTrue(kinds.contains(PaymentEvidence.KIND_MERCHANT_LABEL))

        // 「限时秒杀 / 立即支付」不是支付凭据。
        assertFalse(PaymentEvidence.hasEvidence("限时秒杀 立即支付 游戏金币"))
        assertTrue(PaymentEvidence.hasEvidence("当前状态 支付成功"))
    }

    @Test
    fun `订单加金额没有完成词时不算SUCCESS_WORD`() {
        val kinds = PaymentEvidence.evidenceKinds("账单详情\n订单号 12345678\n金额：88.00")
        assertFalse(kinds.contains(PaymentEvidence.KIND_SUCCESS_WORD))
        assertTrue(kinds.contains(PaymentEvidence.KIND_ORDER_ID))
        assertTrue(kinds.contains(PaymentEvidence.KIND_AMOUNT))
    }
}
