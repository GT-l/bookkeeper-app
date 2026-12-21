package com.azu.bookkeeper.automation.service

import android.content.Context
import android.content.Intent
import com.azu.bookkeeper.automation.permission.A11yAlertBus
import com.azu.bookkeeper.automation.permission.AccessibilityAnomaly
import com.azu.bookkeeper.automation.permission.AccessibilityFacts
import com.azu.bookkeeper.automation.permission.AccessibilityHealth
import com.azu.bookkeeper.automation.permission.AccessibilitySituation
import com.azu.bookkeeper.automation.permission.AccessibilityStateClassifier
import com.azu.bookkeeper.automation.permission.PermissionGuide
import com.azu.bookkeeper.automation.runtime.AutomationRuntimeController
import com.azu.bookkeeper.automation.runtime.FaultTimeline
import com.azu.bookkeeper.automation.runtime.ServiceRecoveryCoordinator
import com.azu.bookkeeper.automation.runtime.TimelineEvent
import com.azu.bookkeeper.core.AccessibilityEventStats
import com.azu.bookkeeper.core.AutomationPause
import com.azu.bookkeeper.core.CaptureDiagnostics
import com.azu.bookkeeper.core.CaptureLog
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * 无障碍存活检查（v1.3.2 起**不再自己常驻通知**）。
 *
 * 阶段 F 整改要点：
 * - 不再通过 WRITE_SECURE_SETTINGS 自动改写 / 摘除重写系统无障碍设置；
 * - 不再把「长时间没有事件」当成服务失效（锁屏 / 息屏本来就没有事件）；
 * - 用 [AccessibilityStateClassifier] 把「从未授权 / 授权关闭 / 系统正在绑定 / 开关开着但未连接 /
 *   已连接但初始化失败 / 页面无节点 / 未收到事件 / OCR 失败 / 用户暂停 / 前台服务停止」
 *   区分开，不再统一说「无障碍权限被系统关闭」；
 * - 只有 READY（已绑定且初始化完成）才撤掉提醒；等待绑定宽限期内不误报；
 * - 提示去重与恢复节流统一在同一个 SharedPreferences 里做。
 */
class A11yWatchdogService : android.app.Service() {

    override fun onBind(intent: Intent?) = null

    /** 已由 AutoCaptureForegroundService 托管，不再独立启动为前台服务。 */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        android.app.Service.START_NOT_STICKY

    companion object {
        private const val PREFS = "a11y_watchdog"
        private const val KEY_LAST_PROMPT = "last_prompt_at"
        private const val KEY_LAST_UNBOUND_PROMPT = "last_unbound_prompt_at"
        private const val KEY_LAST_SITUATION = "last_situation"
        /** 首次异常立即提示，后续同类提示节流 10 分钟，避免反复打扰。 */
        private const val PROMPT_INTERVAL_MS = 10 * 60_000L

        /**
         * 由自动记账前台服务 / 主界面 / 服务解绑时调用；整段 runCatching，绝不影响宿主服务。
         */
        fun checkNow(context: Context) {
            runCatching {
                val app = context.applicationContext
                val entry = runCatching {
                    EntryPointAccessors.fromApplication(app, WatchdogEntryPoint::class.java)
                }.getOrNull() ?: return
                val guide = runCatching { entry.permissionGuide() }.getOrNull() ?: return
                val channels = runCatching { entry.channels() }.getOrNull()

                val enabled = guide.isAccessibilityEnabled()
                val bound = guide.isAccessibilityServiceBound()
                val ready = guide.isAccessibilityServiceReady()
                val everConnected = guide.accessibilityServiceEverConnected()
                val stats = runCatching { AccessibilityEventStats.snapshot(app) }.getOrNull()
                val lastCapture = runCatching { CaptureDiagnostics.last(app) }.getOrNull()
                val rt = AutomationRuntimeController.snapshot()
                val facts = AccessibilityFacts(
                    userEnabled = true,
                    permissionGranted = enabled,
                    everConnected = everConnected,
                    bound = bound,
                    initialized = bound && ready,
                    initFailed = bound && !ready && rt.initFailed,
                    processAgeMs = guide.processAgeMs(),
                    paused = runCatching { AutomationPause.isPaused(app) }.getOrDefault(false),
                    fgsRunning = ServiceRecoveryCoordinator.isRunningInCurrentProcess(app),
                    eventCountToday = stats?.total ?: 0,
                    paymentEventCountToday = stats?.paymentTotal ?: 0,
                    lastCaptureFailed = lastCapture != null && !lastCapture.success,
                    lastCaptureReasonName = lastCapture?.reason?.name.orEmpty(),
                    screenshotAvailable = channels?.anyChannelReady() ?: true,
                    ocrAvailable = rt.ocrAvailable,
                    pageReadable = rt.pageReadable
                )
                val situation = AccessibilityStateClassifier.classify(facts)
                recordSituation(app, situation)

                when (situation) {
                    AccessibilitySituation.READY -> {
                        // 只有真正就绪才撤掉「识屏没在工作」提醒
                        CaptureHealthNotifier.clear(app)
                        return
                    }
                    AccessibilitySituation.BINDING,
                    AccessibilitySituation.PAUSED -> {
                        // 系统正在绑定（进程启动 15s 宽限）或用户主动暂停：不打扰
                        return
                    }
                    AccessibilitySituation.NEVER_AUTHORIZED -> {
                        CaptureHealthNotifier.notifyUnavailable(
                            app, "无障碍识屏还没开启，付款后不会自动记账"
                        )
                        return
                    }
                    AccessibilitySituation.PERMISSION_OFF -> {
                        // 授权被关闭（用户主动关闭或系统撤销）：只提示，不自动写回系统设置
                        CaptureHealthNotifier.notifyUnavailable(
                            app, "无障碍授权已关闭，付款后不会自动记账"
                        )
                        publishThrottled(
                            app, guide,
                            key = KEY_LAST_PROMPT,
                            situation = situation,
                            title = "无障碍授权已关闭",
                            detail = "系统里的「少花点儿」无障碍开关处于关闭状态" +
                                "（最后连接：${lastConnectedText(guide)}）。App 不会自动改写系统设置，需要你手动重新打开。",
                            advice = AccessibilityStateClassifier.advice(situation) +
                                "\n" + AccessibilityStateClassifier.romHint(android.os.Build.MANUFACTURER)
                        )
                        return
                    }
                    AccessibilitySituation.ENABLED_NOT_CONNECTED,
                    AccessibilitySituation.CONNECTED_INIT_FAILED -> {
                        CaptureHealthNotifier.notifyUnavailable(
                            app,
                            if (situation == AccessibilitySituation.CONNECTED_INIT_FAILED) {
                                "无障碍服务已连接但初始化失败，识屏暂不可用"
                            } else {
                                "无障碍开关还开着，但服务没有连接，付款后不会自动记账"
                            }
                        )
                        publishThrottled(
                            app, guide,
                            key = KEY_LAST_UNBOUND_PROMPT,
                            situation = situation,
                            title = situation.label,
                            detail = if (situation == AccessibilitySituation.CONNECTED_INIT_FAILED) {
                                "服务已绑定，但关键识屏组件初始化失败" +
                                    rt.lastError.let { if (it.isBlank()) "" else "（$it）" } +
                                    "。识屏功能当前不可用。"
                            } else {
                                "系统设置里无障碍开关是开的，但服务实际没有连接" +
                                    "（最后连接：${lastConnectedText(guide)}）。" +
                                    "App 不会自动摘除/重写系统设置，需要你手动把开关关掉再打开一次。"
                            },
                            advice = AccessibilityStateClassifier.advice(situation)
                        )
                        return
                    }
                    else -> {
                        // 服务已就绪但当前处于页面无节点 / 未收到事件 / OCR 失败 / 规则未命中等
                        // 局部状态：不弹「权限被关闭」的全局误报，交给自检页与识屏自身提示。
                        CaptureHealthNotifier.clear(app)
                        return
                    }
                }
            }
        }

        private fun recordSituation(app: Context, situation: AccessibilitySituation) {
            runCatching {
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val last = prefs.getString(KEY_LAST_SITUATION, null)
                if (last != situation.name) {
                    prefs.edit().putString(KEY_LAST_SITUATION, situation.name).apply()
                    FaultTimeline.record(
                        app, TimelineEvent.A11Y_PERMISSION_CHANGE,
                        "situation=${situation.name}"
                    )
                    CaptureLog.forceInfo(app, "A11Y", "守护状态变化：${situation.name}")
                }
            }
        }

        private fun lastConnectedText(guide: PermissionGuide): String {
            val t = guide.accessibilityLastConnectedAt()
            if (t <= 0L) return "从未连上"
            val fmt = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault())
            return fmt.format(java.util.Date(t))
        }

        /** 发布前复核实时状态 + 统一节流；展示后才去重由 UI 侧 markReported 完成。 */
        private fun publishThrottled(
            app: Context,
            guide: PermissionGuide,
            key: String,
            situation: AccessibilitySituation,
            title: String,
            detail: String,
            advice: String
        ) {
            // 发布前复核：期间用户可能已手动打开并完成初始化，避免误报
            if (guide.isAccessibilityEnabled() && guide.isAccessibilityServiceReady()) {
                CaptureHealthNotifier.clear(app)
                CaptureLog.forceInfo(app, "A11Y", "守护展示前复核：服务已就绪，丢弃本次提示")
                return
            }
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val last = prefs.getLong(key, 0L)
            if (now - last in 0 until PROMPT_INTERVAL_MS) return
            prefs.edit().putLong(key, now).apply()
            val anomaly = AccessibilityAnomaly(
                title = title,
                detail = detail,
                advice = advice,
                signature = "watchdog:${situation.name}:${guide.accessibilityLastConnectedAt()}:" +
                    "${guide.accessibilityLastDisconnectedAt()}"
            )
            A11yAlertBus.publish(anomaly)
            runCatching { AccessibilityHealth.markReported(app, anomaly) }
            CaptureLog.forceInfo(app, "A11Y", "守护检测到异常 situation=${situation.name} title=$title")
        }

        /**
         * 无障碍服务初始化完成（READY）后清掉提示节流，下次再失效能立刻提醒。
         * 由 [PaymentAccessibilityService] 初始化成功后调用（不在 onServiceConnected 立即调用）。
         */
        fun onRestored(context: Context) {
            runCatching {
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_LAST_PROMPT, 0L)
                    .putLong(KEY_LAST_UNBOUND_PROMPT, 0L)
                    .apply()
            }
        }

        fun lastSituation(context: Context): AccessibilitySituation? = runCatching {
            val name = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LAST_SITUATION, null) ?: return@runCatching null
            AccessibilitySituation.valueOf(name)
        }.getOrNull()
    }
}

/** 惰性依赖：不用 @AndroidEntryPoint 字段注入，避免宿主服务启动期依赖异常。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WatchdogEntryPoint {
    fun permissionGuide(): PermissionGuide
    fun channels(): com.azu.bookkeeper.automation.capture.CaptureChannels
}
