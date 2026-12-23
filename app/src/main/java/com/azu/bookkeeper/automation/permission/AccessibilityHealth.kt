package com.azu.bookkeeper.automation.permission

import android.content.Context
import android.os.Build
import com.azu.bookkeeper.core.CaptureLog
import com.azu.bookkeeper.core.RomCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一次「无障碍被系统关闭 / 被解绑」的异常快照。
 *
 * @param signature 同一现场只弹一次，避免用户每次回到页面都被同一个弹窗打断。
 */
data class AccessibilityAnomaly(
    val title: String,
    val detail: String,
    val advice: String,
    val signature: String
)

/** 根据授权、进程和实际绑定状态诊断，单次断开无法推断系统撤权原因。 */
object AccessibilityHealth {

    private const val PREFS = "accessibility_health"
    /** v1.6.0：进程启动后给系统重新绑定服务的宽限期（与 PermissionGuide 同口径）。 */
    private const val UNBOUND_GRACE_MS = 15_000L
    private const val KEY_LAST_ENABLED = "last_enabled"
    private const val KEY_LAST_REPORTED = "last_reported"
    private const val KEY_REVOKE_COUNT = "revoke_count"
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())

    /** 服务真正连上时记一笔「曾经开启」。 */
    fun onServiceConnected(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_LAST_ENABLED, true).apply()
        }
    }

    /**
     * v1.4.7：UI **真正展示**异常后调用，标记该现场已提示、累计撤销次数 +1。
     * 与 [detect] 的纯查询配合：detect 只负责发现，markReported 负责去重，
     * 避免出现「检测方抢先消费、展示方拿不到」导致弹窗永远不出来的问题。
     * 重复调用同一 signature 不会重复计数。
     */
    fun markReported(context: Context, anomaly: AccessibilityAnomaly) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (anomaly.signature == prefs.getString(KEY_LAST_REPORTED, "")) return@runCatching
            prefs.edit()
                .putString(KEY_LAST_REPORTED, anomaly.signature)
                .putInt(KEY_REVOKE_COUNT, prefs.getInt(KEY_REVOKE_COUNT, 0) + 1)
                .apply()
        }
    }

    /**
     * 阶段 F 整改：默认**停止**通过 WRITE_SECURE_SETTINGS 自动改写系统无障碍设置。
     *
     * 旧实现会直接把本服务写回 ENABLED_ACCESSIBILITY_SERVICES，并在 tryRebind 里
     * 「摘掉再写回」强制系统重新绑定。这有两个问题：
     * 1. 会覆盖用户主动关闭权限的操作（用户关掉，App 又偷偷打开）；
     * 2. 反复改写系统设置会导致系统反复解绑，读回开关成功也被错当成功能恢复。
     *
     * 现在只做诊断与用户主动恢复引导，返回 false。保留函数签名做迁移兼容。
     */
    @Deprecated("阶段 F：不再自动改写系统无障碍设置，仅保留诊断与引导")
    fun tryRestore(context: Context): Boolean {
        runCatching {
            CaptureLog.forceInfo(
                context.applicationContext, "A11Y",
                "tryRestore 已停用：不自动改写系统无障碍设置，改为引导用户手动开启"
            )
        }
        return false
    }

    /**
     * 阶段 F 整改：默认停止「摘掉再写回」强制重绑。保留签名做迁移兼容，恒返回 false。
     * 正确做法是等待系统重新绑定窗口，超时后提示用户手动关掉再打开。
     */
    @Deprecated("阶段 F：不再自动摘除并重写无障碍组件")
    fun tryRebind(context: Context): Boolean {
        runCatching {
            CaptureLog.forceInfo(
                context.applicationContext, "A11Y",
                "tryRebind 已停用：不自动摘除/重写无障碍组件，等待系统绑定并提示用户手动恢复"
            )
        }
        return false
    }

    /** 阶段 F：WRITE_SECURE_SETTINGS 是否授予只作诊断展示，不再用于自动改系统设置。 */
    fun canAutoRestore(context: Context): Boolean = runCatching {
        context.applicationContext.checkCallingOrSelfPermission(
            android.Manifest.permission.WRITE_SECURE_SETTINGS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /**
     * v1.4.7 修复「关闭提示不弹窗」：detect 改成**纯查询**，不再消费异常现场。
     *
     * 旧实现是消费型的：每次调用都写 KEY_LAST_ENABLED=当前值、写 KEY_LAST_REPORTED，
     * 于是「谁先调用谁吃掉唯一一次异常」。MainActivity.onResume 无条件先调用并丢弃结果，
     * 真正会弹窗的设置页 / 自检页 ViewModel 再调用时 closed 已经是 false、签名也已命中 →
     * 返回 null → 永远不弹窗。改为：
     * - closed 判据 = 「系统开关关 + 曾经连上过」，不依赖影子状态的翻转；
     * - 去重 / 计数由 [markReported] 在 UI 真正展示后完成，detect 本身零副作用（除影子状态记录）。
     * 这样多个调用点可重复拿到同一现场，由展示方负责去重，不再互相抢食。
     */
    fun detect(context: Context, guide: PermissionGuide): AccessibilityAnomaly? = runCatching {
        val app = context.applicationContext
        val enabled = guide.isAccessibilityEnabled()
        val everConnected = guide.accessibilityServiceEverConnected()
        val lastConnected = guide.accessibilityLastConnectedAt()
        val lastDisconnected = guide.accessibilityLastDisconnectedAt()
        val lifespanMs = guide.accessibilityLastLifespanMs()
        val source = guide.installSourceText()
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val wasEnabled = prefs.getBoolean(KEY_LAST_ENABLED, false)
        prefs.edit().putBoolean(KEY_LAST_ENABLED, enabled).apply()

        if (!everConnected) return@runCatching null

        // v1.4.7：不再用 wasEnabled 翻转作前提——用户关闭无障碍后，任何时刻来查都能发现
        val closed = !enabled
        val unbound = enabled && !guide.isAccessibilityServiceBound() &&
            guide.bindingAgeMs() >= UNBOUND_GRACE_MS
        if (!closed && !unbound) return@runCatching null

        val signature = "${if (closed) "closed" else "unbound"}:$enabled:$lastConnected:$lastDisconnected"
        if (signature == prefs.getString(KEY_LAST_REPORTED, "")) return@runCatching null

        val revokeCount = prefs.getInt(KEY_REVOKE_COUNT, 0) + 1
        val verdict = diagnose(
            enabled, everConnected, lifespanMs, revokeCount, source,
            guide.accessibilityPidStable(), guide.accessibilityConnectCount(), Build.VERSION.SDK_INT
        )

        val connectedText = if (lastConnected > 0L) timeFormat.format(Date(lastConnected)) else "从未连上"
        val disconnectedText = if (lastDisconnected > 0L) timeFormat.format(Date(lastDisconnected)) else "无记录"
        // 阶段 F：用 13 类情境分类给出更准确的细分原因，不再把所有异常都归成「权限被系统关闭」
        val situation = runCatching {
            val runtime = com.azu.bookkeeper.automation.runtime.AutomationRuntimeController.snapshot()
            AccessibilityStateClassifier.classify(
                AccessibilityFacts(
                    userEnabled = true,
                    permissionGranted = enabled,
                    everConnected = everConnected,
                    bound = guide.isAccessibilityServiceBound(),
                    initialized = runtime.initialized,
                    initFailed = runtime.initFailed,
                    processAgeMs = guide.processAgeMs()
                )
            )
        }.getOrNull()
        val detail = buildString {
            append("检测到无障碍服务异常：")
            append(if (closed) "系统开关已关闭" else "开关还开着，但服务已停止运行（系统尚未重新绑定，或服务被解绑 / 初始化失败）")
            if (situation != null) append("\n细分原因：${situation.label}")
            append("。\n最后连接：$connectedText")
            append("\n最后断开：$disconnectedText")
            append("\n本次服务存活：${formatDuration(lifespanMs)}")
            append("\n累计异常提示：$revokeCount 次 / 累计连接 ${guide.accessibilityConnectCount()} 次")
            append("\n进程 pid 是否稳定：${if (guide.accessibilityPidStable()) "是（进程未被杀）" else "否 / 数据不足"}")
            append("\n安装来源：$source")
            append("\n机型：${RomCompat.displayName()}")
            append("\n\n诊断结论：$verdict")
        }
        val advice = if (closed) {
            AccessibilityStateClassifier.advice(AccessibilitySituation.PERMISSION_OFF)
        } else {
            "开关还亮着但服务没有就绪：系统可能正在重新绑定（首次授权 / 进程重启后的 15 秒宽限期内属正常）；" +
                "超过宽限期仍未恢复时，请点「去开启」，在系统无障碍页把「少花点儿」关掉再重新打开一次。" +
                "App 不会自动改写系统无障碍设置，也不会替你重新打开已关闭的授权。"
        }
        CaptureLog.force(
            app, "A11Y",
            "无障碍异常 kind=${if (closed) "closed" else "unbound"} enabled=$enabled " +
                "wasEnabled=$wasEnabled lastConnected=$lastConnected lastDisconnected=$lastDisconnected " +
                "lifespan=${lifespanMs}ms revokeCount=$revokeCount pidStable=${guide.accessibilityPidStable()} " +
                "source=$source api=${Build.VERSION.SDK_INT} device=${RomCompat.displayName()}"
        )
        AccessibilityAnomaly(
            title = if (closed) "无障碍授权已关闭" else "无障碍开关还开着，但服务已失效",
            detail = detail,
            advice = advice,
            signature = signature
        )
    }.getOrNull()

    /** 安装来源是否属于侧载。com.android.packageinstaller = 用户手动装 APK，最常见也最容易被漏判。 */
    private fun isSideloaded(source: String): Boolean {
        if (source.isBlank()) return true
        val s = source.lowercase(Locale.getDefault())
        if (s.contains("读取失败") || s.contains("未知") || s.contains("侧载")) return true
        if (s.contains("packageinstaller") || s.contains("com.android.shell") ||
            s.contains("adb") || (s.contains("installer") && !s.contains("store"))) return true
        // 明确的应用商店来源不算侧载
        if (s.contains("play.google") || s.contains("vivo") || s.contains("bbk") ||
            s.contains("market") || s.contains("appstore") || s.contains("huawei") ||
            s.contains("xiaomi") || s.contains("oppo") || s.contains("tencent")) return false
        return true
    }

    private fun diagnose(
        enabled: Boolean,
        everConnected: Boolean,
        lifespanMs: Long,
        revokeCount: Int,
        source: String,
        pidStable: Boolean,
        connectCount: Int,
        apiLevel: Int
    ): String {
        if (!everConnected) return "服务从未连上过，请先在系统无障碍里开启少花点儿。"
        if (enabled) {
            return "组件仍已登记。请核对服务绑定、初始化和最近识屏结果，单看开关无法判断读屏是否正常。"
        }
        return buildString {
            append("当前未检测到授权。无法仅凭断开记录区分手动关闭、系统策略或其他原因。")
            if (pidStable) append("最近连接进程相同（共 $connectCount 次连接）。")
            if (lifespanMs > 0L) append("上次连接持续 ${formatDuration(lifespanMs)}。")
            if (revokeCount >= 2) append("已多次提示异常，请对照时间线排查。")
            if (isSideloaded(source) && apiLevel >= 33) append("请查看系统是否提示受限设置。")
        }
    }

    private fun formatDuration(ms: Long): String = when {
        ms <= 0L -> "无记录"
        ms < 1000L -> "${ms}ms"
        ms < 60_000L -> String.format(Locale.getDefault(), "%.1f 秒", ms / 1000.0)
        else -> String.format(Locale.getDefault(), "%.1f 分钟", ms / 60_000.0)
    }

    private fun revokeCount(context: Context): Int = runCatching {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_REVOKE_COUNT, 0)
    }.getOrDefault(0)

    fun stableRunGuide(): List<String> = listOf(
        "先打开识屏自检，分别核对系统授权、服务连接、初始化状态和暂停状态。",
        "授权关闭时，请在系统无障碍设置中自行开启。若系统提示安装来源受限，请先确认应用来源可信。",
        "授权仍在但服务未连接时，等待 15 秒。若仍未恢复，请手动关闭再打开本服务。",
        "服务已连接时点「恢复识屏」，然后回到单笔已完成的账单页重试。无文字的自绘页面需要另行授权截图，禁止截屏的页面请手动记账。",
        "若锁屏后反复断开，请检查本机后台管理并对照高级诊断中的连接和进程退出时间。"
    )

    /** 可复制的 ADB 一次性授权命令，用户点「复制稳定运行说明」即可带走。 */
    fun adbUnlockText(): String = """
少花点儿 · ADB 一次性解除「受限设置」（无需 root / 无需解锁）

前提：手机开启「开发者选项 → USB 调试」，电脑装 adb 并授权；Android 11+ 也可用无线调试 adb connect。
这是一次性部署授权，App 运行时不依赖 adb。

1. 解除受限设置：
   adb shell appops set com.azu.bookkeeper ACCESS_RESTRICTED_SETTINGS allow
   若提示未知 op，改用完整名：
   adb shell appops set com.azu.bookkeeper android:access_restricted_settings allow
2. 复核结果应为 allow：
   adb shell appops get com.azu.bookkeeper ACCESS_RESTRICTED_SETTINGS
3. 可选：把服务登记进系统列表（先 get，再用冒号追加，别覆盖已有的其它无障碍服务）：
   adb shell settings get secure enabled_accessibility_services
   adb shell settings put secure enabled_accessibility_services "<上一步结果>:com.azu.bookkeeper/com.azu.bookkeeper.automation.service.PaymentAccessibilityService"
4. 回到 设置 → 快捷与辅助 → 无障碍 → 已下载的服务，打开少花点儿，静置 5 分钟确认不再被关。
5. 【长时间运行后开关又被关 → 诊断与手动恢复】
   App 默认不再自动改写系统无障碍设置（不会覆盖你主动关闭的授权）。
   系统关闭授权或服务未就绪时，自检页会区分「授权已关闭 / 系统正在绑定 / 已连接但初始化失败 / 暂停」等实际状态，
   并提供「恢复识屏」入口，按提示到系统无障碍页重新打开即可。

仓库内一键脚本：scripts/android_unlock_accessibility.sh {status|unlock|check|grant|restore}
""".trimIndent()

    fun stableRunGuideText(): String = buildString {
        appendLine("少花点儿 · ${RomCompat.keepAliveLabel()}")
        stableRunGuide().forEachIndexed { index, line -> appendLine("${index + 1}. $line") }
        appendLine()
        appendLine(adbUnlockText())
        appendLine()
        appendLine("说明：应用无法绕过系统权限修改无障碍开关，只能检测异常并给出系统侧解法。")
    }

    /** 复制给开发者的完整诊断：状态 + 时间线 + 自动结论 + 解法 + ADB 命令 + 最近日志。 */
    fun reportText(context: Context, guide: PermissionGuide): String = runCatching {
        val app = context.applicationContext
        val connected = guide.accessibilityLastConnectedAt()
        val disconnected = guide.accessibilityLastDisconnectedAt()
        val lifespanMs = guide.accessibilityLastLifespanMs()
        val source = guide.installSourceText()
        val count = revokeCount(app)
        val pidStable = guide.accessibilityPidStable()
        buildString {
            appendLine("=== 无障碍诊断 ===")
            appendLine("机型：${RomCompat.displayName()}")
            appendLine("Android：${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("系统开关：${if (guide.isAccessibilityEnabled()) "开" else "关"}")
            appendLine("服务曾连接：${guide.accessibilityServiceEverConnected()}")
            appendLine("最后连接：${if (connected > 0L) timeFormat.format(Date(connected)) else "从未连上"}")
            appendLine("最后断开：${if (disconnected > 0L) timeFormat.format(Date(disconnected)) else "无记录"}")
            appendLine("本次服务存活：${formatDuration(lifespanMs)}")
            appendLine("累计连接 / 异常提示：${guide.accessibilityConnectCount()} 次 / $count 次")
            appendLine("进程 pid 是否稳定：${if (pidStable) "是（多次连接 pid 相同，进程未被杀）" else "否 / 数据不足"}")
            appendLine("连接时 pid：${guide.accessibilityConnectPid()} · 进程已运行 ${formatDuration(guide.accessibilityProcessAgeAtConnectMs())}")
            appendLine("截屏能力：${guide.accessibilityCanTakeScreenshot()}（能力声明不代表已启用截屏）")
            appendLine("安装来源：$source${if (isSideloaded(source)) "（侧载）" else ""}")
            appendLine("WRITE_SECURE_SETTINGS：" +
                if (canAutoRestore(app)) "已授予（仅作诊断，App 不会自动改写系统无障碍设置）" else "未授予（不影响使用）")
            appendLine("运行时状态：${com.azu.bookkeeper.automation.runtime.AutomationRuntimeController.displayState().label}" +
                "（绑定=${guide.isAccessibilityServiceBound()}，就绪=${guide.isAccessibilityServiceReady()}）")
            appendLine("会话 ID：${com.azu.bookkeeper.automation.runtime.AutomationRuntimeController.currentSessionId()}" +
                " · 进程 PID：${android.os.Process.myPid()}")
            appendLine()
            appendLine("=== 诊断结论 ===")
            appendLine(diagnose(guide.isAccessibilityEnabled(), guide.accessibilityServiceEverConnected(),
                lifespanMs, count, source, pidStable, guide.accessibilityConnectCount(), Build.VERSION.SDK_INT))
            appendLine()
            appendLine(stableRunGuideText())
            appendLine("=== 最近识屏日志（400 行）===")
            appendLine(CaptureLog.export(app, 400))
        }
    }.getOrElse { t ->
        "无障碍诊断生成失败：${t.javaClass.simpleName}: ${t.message}\n\n" +
            CaptureLog.export(context.applicationContext, 200)
    }
}
