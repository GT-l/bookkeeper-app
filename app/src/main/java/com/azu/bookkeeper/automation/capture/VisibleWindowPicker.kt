package com.azu.bookkeeper.automation.capture

/**
 * v1.5.0：通知栏识屏的「目标窗口」选择（纯函数，可 JVM 单测）。
 *
 * 背景：从通知栏点「识屏记账」时，下拉面板通常仍处于展开状态，
 * `getWindows()` 会同时返回桌面 / 通知栏 / 目标应用多个窗口，而**没有一个应用窗口是 active 的**。
 * 旧实现「有 active 取 active，否则取第一个」会把桌面或无关浮层当成目标页面，
 * 表现为「识别不准 / 什么都没识别到」。
 *
 * 这里改用「层级 + 内容证据」排序：
 * 1. 窗口层级（layer）是主信号：当前应用即使不是 active，也仍是应用层里最靠上的；
 * 2. active / focused 再加权；
 * 3. 含支付成功、单号、金额等交易证据的窗口加权；
 * 4. 文本更丰富的窗口略占优；
 * 5. 桌面 / 启动器包名重罚，避免把桌面当成账单页。
 *
 * 只做排序，不产生候选；真正的文本仍来自 [ScreenTextCollector.collectVisible]。
 */
object VisibleWindowPicker {

    data class Candidate(
        val packageName: String,
        val isActive: Boolean,
        val isFocused: Boolean,
        val text: String,
        /** 窗口层级，越大越靠上。用来在多个应用窗口里锁定「最上面那个」。 */
        val layer: Int = 0
    )

    /** 桌面 / 启动器包名：内容再多也不是用户想记的那一笔。 */
    private val LAUNCHER_HINTS = listOf(
        "launcher", "com.android.systemui", "com.android.keyguard",
        "com.google.android.apps.nexuslauncher", "com.miui.home",
        "com.huawei.android.launcher", "com.oppo.launcher", "com.vivo.launcher"
    )

    fun isLauncherPackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty()) return false
        return LAUNCHER_HINTS.any { pkg.contains(it) }
    }

    /** 分数越高越像「用户刚在看的那一笔」。空文本直接淘汰。 */
    fun score(candidate: Candidate): Int {
        if (candidate.text.isBlank()) return Int.MIN_VALUE
        // 层级是主信号：通知栏展开时没有 active 应用窗口，但当前应用仍是应用层里最靠上的那个。
        // 交易证据 / 文本量只在同层或层级相近时做区分，避免把后台残留的旧账单页抢过来。
        var result = candidate.layer * 1_000
        if (candidate.isActive) result += 500
        if (candidate.isFocused) result += 250
        if (ForegroundShadeGuard.hasPaymentEvidence(candidate.text)) result += 80
        if (PaymentScreenRecognizer.hasTransactionSignal(candidate.text)) result += 30
        result += candidate.text.lines().count { it.isNotBlank() }.coerceAtMost(30)
        if (isLauncherPackage(candidate.packageName)) result -= 100_000
        return result
    }

    /** 返回分数最高的候选；全部为空时返回 null。 */
    fun pick(candidates: List<Candidate>): Candidate? {
        var best: Candidate? = null
        var bestScore = Int.MIN_VALUE
        for (candidate in candidates) {
            val score = score(candidate)
            if (score > bestScore) {
                best = candidate
                bestScore = score
            }
        }
        return best
    }
}
