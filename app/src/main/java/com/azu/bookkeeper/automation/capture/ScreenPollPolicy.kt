package com.azu.bookkeeper.automation.capture

/**
 * v1.3.28：主动扫描的「当前包名」回落（纯函数，可 JVM 单测）。
 *
 * 真机现象：微信「支付 → 账单详情」是自绘 WebView，`rootInActiveWindow` 可能直接返回 null。
 * 旧扫描代码先取 `root.packageName`，再判「是不是支付应用」——root 为 null 时包名是空串，
 * 白名单判定直接 false，整轮扫描什么都不做；连一行日志都没有。
 * 事件链路在 realme 上又不投递，于是用户点开任意一笔账单都毫无反应。
 *
 * 回落顺序（只认「刚才确实在支付应用里」，不做任何跨应用猜测）：
 * 1. 活动窗口根节点自带的包名；
 * 2. `getWindows()` 里其它窗口的包名（微信支付常跑在 `:tools` 子进程 / 独立窗口）；
 * 3. 最近 [LAST_PACKAGE_TTL_MS] 内刚确认过的支付应用包名（用户刚从微信点进账单）。
 *
 * 超时后不再回落，避免用户已经切到别的 App 还继续拿微信名义截图 OCR。
 */
object ScreenPollPolicy {

    /**
     * 最近一次确认包名可用的时长。
     * v1.4.8（S-01）：10s → 3s。root 与 windows 都为空时才会走这里，
     * 缩短窗口可降低「用户已切到别的 App、仍按微信名义继续扫描」的误判。
     */
    const val LAST_PACKAGE_TTL_MS = 3_000L

    fun resolvePackage(
        rootPackage: String,
        windowPackages: List<String>,
        lastPackage: String,
        lastSeenAtMillis: Long,
        nowMillis: Long
    ): String {
        val root = rootPackage.trim()
        if (root.isNotEmpty()) return root
        windowPackages.firstOrNull { it.trim().isNotEmpty() }?.trim()?.let { return it }
        if (lastPackage.isBlank() || lastSeenAtMillis <= 0L) return ""
        val elapsed = nowMillis - lastSeenAtMillis
        // 时钟回拨（elapsed < 0）也按「刚刚」处理，不因此丢掉可用的包名
        return if (elapsed <= LAST_PACKAGE_TTL_MS) lastPackage else ""
    }
}
