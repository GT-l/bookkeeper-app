package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.domain.model.CaptureType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.4.8（B-02）：通知来源的 NEUTRAL 事件也必须被拦下。 */
class CaptureAdmissionPolicyTest {

    @Test
    fun `通知来源的 NEUTRAL 进入内部划转丢弃分支`() {
        val event = CaptureEvent(
            eventId = 1L,
            captureType = CaptureType.NOTIFICATION,
            rawText = "零钱提现成功 ¥100.00",
            direction = BillDirection.NEUTRAL.name,
            sceneType = PaymentScene.WECHAT_WITHDRAW.name
        )
        assertTrue(CaptureAdmissionPolicy.isInternalTransfer(event))
    }

    @Test
    fun `通知来源的普通支出不丢弃`() {
        val event = CaptureEvent(
            eventId = 2L,
            captureType = CaptureType.NOTIFICATION,
            rawText = "微信支付 支付成功 ¥21.60",
            direction = BillDirection.EXPENSE.name
        )
        assertFalse(CaptureAdmissionPolicy.isInternalTransfer(event))
    }
}
