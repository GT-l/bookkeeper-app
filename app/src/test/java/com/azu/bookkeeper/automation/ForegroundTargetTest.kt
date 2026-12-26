package com.azu.bookkeeper.automation

import com.azu.bookkeeper.automation.capture.ForegroundTarget
import com.azu.bookkeeper.automation.capture.ForegroundTarget.State
import org.junit.Assert.*
import org.junit.Test

class ForegroundTargetTest {
    @Test fun statusBarCannotMaskFocusedApp() {
        val small = ForegroundTarget.expanded(1080, 95, 1080, 2400)
        assertEquals(State.APP, ForegroundTarget.resolve("com.android.systemui", true, small))
        assertEquals(State.APP, ForegroundTarget.resolve("com.tencent.mm", false, small))
        assertEquals(State.UNKNOWN, ForegroundTarget.resolve("com.android.systemui", false, small))
    }
    @Test fun panelWinsOverBackgroundApp() {
        val large = ForegroundTarget.expanded(1080, 2300, 1080, 2400)
        assertEquals(State.PANEL, ForegroundTarget.resolve("com.tencent.mm", true, large))
    }
    @Test fun virtualNodesRequireSingleCompletedBill() {
        val shell = "全部账单"
        val full = "$shell\n高速公路\n−2.00\n当前状态\n支付成功\n支付时间\n交易单号 1234567890"
        assertEquals(full, ForegroundTarget.recoverWechat(shell, full))
        assertEquals(shell, ForegroundTarget.recoverWechat(shell, "$full\n按住说话"))
        assertEquals(shell, ForegroundTarget.recoverWechat(shell, "$full\n已退款"))
        assertEquals(shell, ForegroundTarget.recoverWechat(shell, "全部账单\n-2.00\n-5.00"))
        val transfer = "你已收款\n¥100.00\n转账时间\n收款时间"
        assertEquals(transfer, ForegroundTarget.recoverWechat("", transfer))
    }
}
