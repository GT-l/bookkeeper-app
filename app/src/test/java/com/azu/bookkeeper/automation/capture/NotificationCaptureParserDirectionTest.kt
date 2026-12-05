package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/** v1.4.8（B-02 / C-02）：通知链路方向判定。 */
class NotificationCaptureParserDirectionTest {

    private fun recognition(
        direction: BillDirection,
        scene: PaymentScene = PaymentScene.UNKNOWN
    ) = PaymentScreenRecognizer.Recognition(
        screen = PaymentScreen.SUCCESS,
        reason = "test",
        confidence = 0.9f,
        scene = scene,
        direction = direction
    )

    @Test
    fun `提现通知保留NEUTRAL`() {
        assertEquals(
            BillDirection.NEUTRAL,
            NotificationCaptureParser.directionOf(
                "零钱提现成功 ¥100.00",
                recognition(BillDirection.NEUTRAL, PaymentScene.WECHAT_WITHDRAW)
            )
        )
    }

    @Test
    fun `收款通知判收入`() {
        assertEquals(
            BillDirection.INCOME,
            NotificationCaptureParser.directionOf(
                "微信支付收款到账 ¥88.00",
                recognition(BillDirection.EXPENSE)
            )
        )
    }

    @Test
    fun `普通支付通知判支出`() {
        assertEquals(
            BillDirection.EXPENSE,
            NotificationCaptureParser.directionOf(
                "微信支付 支付成功 ¥21.60",
                recognition(BillDirection.EXPENSE)
            )
        )
    }
}
