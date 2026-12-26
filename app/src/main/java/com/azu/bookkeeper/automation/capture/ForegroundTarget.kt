package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.dedup.MoneyKey

object ForegroundTarget {
    enum class State { APP, PANEL, UNKNOWN }

    fun resolve(root: String, app: Boolean, panel: Boolean): State = when {
        panel -> State.PANEL
        app || root.isNotBlank() && !ForegroundShadeGuard.isSystemUiPackage(root) -> State.APP
        else -> State.UNKNOWN
    }

    fun expanded(width: Int, height: Int, screenWidth: Int, screenHeight: Int): Boolean =
        screenWidth > 0 && screenHeight > 0 && width >= screenWidth / 2 && height >= screenHeight / 3

    fun recoverWechat(visible: String, extended: String): String {
        if (visible == extended || WechatReceipt.isDetail(visible) ||
            WechatNonPaymentPageGuard.shouldSkip(PaymentScreenRecognizer.WECHAT, visible) ||
            PaymentSceneSilencer.shouldSilence(visible)) return visible
        val detail = WechatReceipt.isDetail(extended)
        val transfer = "转账时间" in extended && "收款时间" in extended && "已收款" in extended
        if ((!detail && !transfer) || BillPagePolicy.rejectScreen(PaymentScreenRecognizer.WECHAT, extended) ||
            RefundPageGuard.isRefundPage(extended) || BillPagePolicy.needsAmount(extended)) return visible
        // 已读到的金额与补全后不一致时，不让另一张单据覆盖当前画面。
        val previous = MoneyKey.fenOf(visible)
        if (previous != null && previous != MoneyKey.fenOf(extended)) return visible
        return extended
    }
}
