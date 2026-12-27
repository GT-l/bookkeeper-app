package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.dedup.MoneyKey

object ForegroundTarget {
    enum class State { APP, PANEL, UNKNOWN }

    data class WindowCandidate(
        val id: Int,
        val packageName: String,
        val isApp: Boolean,
        val isSystem: Boolean,
        val isActive: Boolean,
        val isFocused: Boolean,
        val width: Int,
        val height: Int,
        val layer: Int = 0
    )

    data class Selection(val state: State, val windowId: Int?)

    /**
     * 纯函数前台窗口选择（供无障碍服务映射到节点）：
     * 1. 系统 rootInActiveWindow 属于普通应用时无条件优先，不能被 windows 列表里另一个
     *    报告 focused 的同包底层窗口（如微信 LauncherUI）或残留的 SystemUI isActive 窗口顶掉；
     * 2. 判定面板展开优先看 activeRoot 是否为 SystemUI，或 SystemUI 窗口 isFocused；
     *    不再把仅有 isActive 的大 SystemUI 窗口当成展开面板（realme UI 收起面板后 isActive 常滞后）；
     * 3. 无 activeRoot 应用时按 focused → active → layer 选唯一最佳应用窗口。
     */
    fun select(
        activeRootId: Int,
        activeRootPkg: String,
        screenWidth: Int,
        screenHeight: Int,
        windows: List<WindowCandidate>
    ): Selection {
        val pkg = PaymentScreenRecognizer.normalizePackage(activeRootPkg)
        val rootIsApp = pkg.isNotBlank() && !ForegroundShadeGuard.isSystemUiPackage(pkg)
        if (rootIsApp) {
            val matched = windows.firstOrNull { it.isApp && it.id == activeRootId }
            return Selection(State.APP, if (matched != null) matched.id else activeRootId)
        }
        val systemUiRootExpanded = windows.firstOrNull { it.id == activeRootId }?.let {
            it.isSystem && expanded(it.width, it.height, screenWidth, screenHeight)
        } ?: ForegroundShadeGuard.isSystemUiPackage(pkg)
        if (systemUiRootExpanded || windows.any {
                it.isSystem && it.isFocused && expanded(it.width, it.height, screenWidth, screenHeight)
            }) return Selection(State.PANEL, null)
        val app = windows.filter {
            it.isApp && it.packageName.isNotBlank() &&
                !ForegroundShadeGuard.isSystemUiPackage(it.packageName)
        }.sortedWith(
            compareByDescending<WindowCandidate> { it.isFocused }
                .thenByDescending { it.isActive }
                .thenByDescending { it.layer }
        ).firstOrNull()
        return if (app != null) Selection(State.APP, app.id) else Selection(State.UNKNOWN, null)
    }

    fun resolve(root: String, app: Boolean, panel: Boolean): State = when {
        panel -> State.PANEL
        app || root.isNotBlank() && !ForegroundShadeGuard.isSystemUiPackage(root) -> State.APP
        else -> State.UNKNOWN
    }

    fun expanded(width: Int, height: Int, screenWidth: Int, screenHeight: Int): Boolean =
        screenWidth > 0 && screenHeight > 0 && width >= screenWidth / 2 && height >= screenHeight / 3

    /**
     * 系统窗口表异常（持续收到微信事件却 ActiveWindowId=-1 / 窗口表只有状态栏）时，
     * foregroundState() 会一直为 UNKNOWN。等待短暂宽限后放行给读屏/截图兜底，
     * 不在「确认前台窗口」一步死等到超时后静默退出。
     */
    fun shouldFallbackOnUnknown(state: State, unknownMs: Long, graceMs: Long): Boolean =
        state == State.UNKNOWN && unknownMs >= graceMs && graceMs >= 0L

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
