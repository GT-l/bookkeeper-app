package com.azu.bookkeeper.automation

import com.azu.bookkeeper.automation.capture.*
import com.azu.bookkeeper.automation.capture.ForegroundTarget.State
import com.azu.bookkeeper.automation.ocr.PaymentTextAnalyzer
import com.azu.bookkeeper.ui.quick.CaptureOutcome
import org.junit.Assert.*
import org.junit.Test

/** 回归 v1.7.6–v1.7.8 合并后「微信自动识别与主动识屏一起失效」的几处真实断点。 */
class WechatCaptureRecoveryTest {
    private val wx = PaymentScreenRecognizer.WECHAT
    private val id = "4200000123456789012345678901"

    private fun appWin(id: Int, pkg: String, focused: Boolean, active: Boolean, layer: Int) =
        ForegroundTarget.WindowCandidate(id, pkg, isApp = true, isSystem = false, focused, active, 1080, 2400, layer)
    private fun sysWin(id: Int, focused: Boolean, active: Boolean) =
        ForegroundTarget.WindowCandidate(id, "com.android.systemui", isApp = false, isSystem = true, focused, active, 1080, 2400)

    @Test fun activeRootAppWindowBeatsOtherFocusedWindowOfSamePackage() {
        // 微信支付页是 activeRoot，底层 LauncherUI 仍报 isFocused：必须选 activeRoot 窗口，不能读成聊天列表。
        val sel = ForegroundTarget.select(
            activeRootId = 11, activeRootPkg = wx, screenWidth = 1080, screenHeight = 2400,
            windows = listOf(
                appWin(10, wx, focused = true, active = true, layer = 10),
                appWin(11, wx, focused = false, active = true, layer = 20)
            )
        )
        assertEquals(State.APP, sel.state)
        assertEquals(11, sel.windowId)
    }

    @Test fun lingeringActiveSystemUiWindowDoesNotBlockForegroundWechat() {
        // realme UI 收起通知栏后 SystemUI 窗口常残留 isActive=true 且全屏 bounds：不应判 PANEL 把读屏全部掐死。
        val sel = ForegroundTarget.select(
            activeRootId = 11, activeRootPkg = wx, screenWidth = 1080, screenHeight = 2400,
            windows = listOf(sysWin(1, focused = false, active = true), appWin(11, wx, focused = true, active = true, layer = 20))
        )
        assertEquals(State.APP, sel.state)
        assertEquals(11, sel.windowId)
    }

    @Test fun realOpenShadeIsStillDetectedAsPanel() {
        val sel = ForegroundTarget.select(
            activeRootId = 1, activeRootPkg = "com.android.systemui", screenWidth = 1080, screenHeight = 2400,
            windows = listOf(sysWin(1, focused = true, active = true), appWin(11, wx, focused = false, active = true, layer = 20))
        )
        assertEquals(State.PANEL, sel.state)
        assertNull(sel.windowId)
    }

    @Test fun noActiveRootPicksFocusedThenHighestLayerApp() {
        val sel = ForegroundTarget.select(
            activeRootId = -1, activeRootPkg = "", screenWidth = 1080, screenHeight = 2400,
            windows = listOf(appWin(10, wx, focused = false, active = true, layer = 30), appWin(12, wx, focused = true, active = true, layer = 20))
        )
        assertEquals(State.APP, sel.state)
        assertEquals(12, sel.windowId)
    }

    private fun assertPageOk(name: String, raw: String, cls: String, dir: BillDirection, fen: Long) {
        val prepared = WechatReceipt.prepare(wx, raw)
        val text = ScreenTextCollector.refine(wx, prepared)
        assertFalse("$name 被 rejectScreen 拦截", BillPagePolicy.rejectScreen(wx, text))
        val rec = WechatReceipt.classify(wx, cls, text)
        assertFalse("$name 误判为聊天页 $rec", rec.reason.startsWith("chat"))
        assertEquals("$name 方向", dir, rec.direction)
        assertTrue("$name canSubmit=false ($rec)", BillPagePolicy.canSubmit(rec, text, wx))
        assertEquals("$name 金额", fen, PaymentTextAnalyzer().analyze(text).amountFen)
        assertTrue("$name 主动识屏凭据", CaptureOutcome(fen, "", rawText = text, packageName = wx).hasReceiptEvidence)
    }

    @Test fun launcherUiHostedPaymentTransferAndDetailAreNotDroppedAsChat() {
        assertPageOk("LauncherUI商户支付成功", "微信支付\n支付成功\n¥25.00\n商户全称\n星巴克咖啡\n支付方式\n零钱", "com.tencent.mm.ui.LauncherUI", BillDirection.EXPENSE, 2500L)
        assertPageOk("LauncherUI转账成功", "转账成功\n¥100.00\n转账给\n张三\n转账单号\n$id\n转账时间\n2026年12月26日 20:00:00", "com.tencent.mm.ui.LauncherUI", BillDirection.EXPENSE, 10000L)
        assertPageOk("LauncherUI账单详情", "全部账单\n星巴克咖啡\n-25.00\n当前状态\n支付成功\n支付时间\n2026年12月26日 20:00:00\n交易单号\n$id", "com.tencent.mm.ui.LauncherUI", BillDirection.EXPENSE, 2500L)
    }

    @Test fun detailWithDiscountLineIsNotTreatedAsBillList() {
        val raw = "全部账单\n京东\n-98.00\n当前状态\n支付成功\n支付时间\n2026年12月26日 20:00:00\n优惠\n-22.00\n交易单号\n$id\n商户单号\n123456789012"
        assertPageOk("带优惠行详情", raw, "com.tencent.mm.ui.LauncherUI", BillDirection.EXPENSE, 9800L)
    }

    @Test fun launcherUiStillBlocksRealChatUiAndHomeTabs() {
        val chat = "微信支付\n支付成功\n¥25.00\n按住说话\n发消息"
        val rec = WechatReceipt.classify(wx, "com.tencent.mm.ui.LauncherUI", chat)
        assertTrue(rec.reason.startsWith("chat") || WechatNonPaymentPageGuard.shouldSkip(wx, chat))
        assertFalse(BillPagePolicy.canSubmit(rec, chat, wx))

        val home = "微信\n通讯录\n发现\n我\n微信支付\n支付成功\n¥25.00"
        assertTrue(WechatNonPaymentPageGuard.shouldSkip(wx, home))
        assertFalse(BillPagePolicy.canSubmit(WechatReceipt.classify(wx, "com.tencent.mm.ui.LauncherUI", home), home, wx))
    }

    @Test fun shellWithRealAmountIsNotForcedIntoScreenshotOnly() {
        assertFalse(WechatReceipt.needsVisualDetail(wx, "全部账单\n当前状态\n支付成功\n-25.00\n支付时间\n交易单号"))
        assertTrue(WechatReceipt.needsVisualDetail(wx, "全部账单\n当前状态\n支付成功\n支付时间\n交易单号"))
    }

    @Test fun unknownWindowStateFallsBackAfterGraceOnly() {
        assertFalse(ForegroundTarget.shouldFallbackOnUnknown(State.APP, 10_000L, 3_000L))
        assertFalse(ForegroundTarget.shouldFallbackOnUnknown(State.PANEL, 10_000L, 3_000L))
        assertFalse(ForegroundTarget.shouldFallbackOnUnknown(State.UNKNOWN, 0L, 3_000L))
        assertFalse(ForegroundTarget.shouldFallbackOnUnknown(State.UNKNOWN, 2_999L, 3_000L))
        assertTrue(ForegroundTarget.shouldFallbackOnUnknown(State.UNKNOWN, 3_000L, 3_000L))
        assertFalse(ForegroundTarget.shouldFallbackOnUnknown(State.UNKNOWN, 5_000L, -1L))
    }

    @Test fun brokenSystemWindowTableOnlyContainsStatusBarYieldsUnknownUntilRestored() {
        val statusBar = ForegroundTarget.WindowCandidate(
            id = 4, packageName = "", isApp = false, isSystem = true,
            isActive = false, isFocused = false, width = 1264, height = 140, layer = 0
        )
        val broken = ForegroundTarget.select(-1, "", 1264, 2780, listOf(statusBar))
        assertEquals(State.UNKNOWN, broken.state)
        val wechatWin = ForegroundTarget.WindowCandidate(
            id = 9508, packageName = wx, isApp = true, isSystem = false,
            isActive = true, isFocused = true, width = 1264, height = 2780, layer = 0
        )
        val restored = ForegroundTarget.select(9508, wx, 1264, 2780, listOf(statusBar, wechatWin))
        assertEquals(State.APP, restored.state)
        assertEquals(9508, restored.windowId)
    }
}
