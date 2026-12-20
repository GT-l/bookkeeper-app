package com.azu.bookkeeper.automation.service

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.azu.bookkeeper.automation.permission.A11yAlertBus
import com.azu.bookkeeper.automation.permission.AccessibilityAnomaly
import com.azu.bookkeeper.automation.permission.AccessibilityHealth
import com.azu.bookkeeper.automation.permission.PermissionGuide
import com.azu.bookkeeper.core.CaptureLog
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * 无障碍存活检查（v1.3.2 起**不再自己常驻通知**）。
 *
 * v1.3.1 的守护服务独立前台通知，加上自动记账与摇一摇，通知栏常驻三条。
 * 现在检查逻辑由「自动记账」前台服务每 15 秒调用 [checkNow]，
 * 全 App 只保留一条常驻通知。
 *
 * 检查内容：系统开关被撤销 → 有 WRITE_SECURE_SETTINGS 就写回并读回验证；
 * 写回后仍被撤销累计 3 次 → 弹底部轻提示引导关闭高级保护 / 用 Shizuku 锁定。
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
        private const val KEY_RESTORE_FAILS = "restore_fails"
        /** v1.4.7：首次关闭立即提示，后续节流 10 分钟，避免反复打扰。 */
        private const val PROMPT_INTERVAL_MS = 10 * 60_000L

        /**
         * 由自动记账前台服务定时调用；整段 runCatching，绝不影响宿主服务。
         *
         * v1.4.3：删除 v1.3.40 的「10 分钟无事件即报解绑」心跳。
         * 锁屏 / 息屏 / 长时间不碰手机时系统本来就不会派发无障碍事件，
         * 把这当成「服务已被关闭」会在第二天早上误报，而用户去系统设置看服务其实好好的。
         * 现在只认系统真实状态：`isAccessibilityEnabled()`（系统开关 + 启用列表）为开即视为健康，
         * 立即撤掉历史误报通知并返回；只有系统开关确实被关闭才继续走恢复 / 引导。
         */
        fun checkNow(context: Context) {
            runCatching {
            val app = context.applicationContext
            val entry = runCatching {
                EntryPointAccessors.fromApplication(app, WatchdogEntryPoint::class.java)
            }.getOrNull() ?: return
            val guide = runCatching { entry.permissionGuide() }.getOrNull() ?: return

            if (guide.isAccessibilityEnabled()) {
                // v1.6.0：开关开着不等于服务在跑。进程被系统杀掉后部分 ROM 不会自动重绑，
                // 系统设置里开关仍亮着、识屏功能却完全不可用，旧逻辑在这里直接 return → 永远没提示。
                if (guide.isAccessibilityEnabledButDead()) {
                    val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    val now = System.currentTimeMillis()
                    // 有 WRITE_SECURE_SETTINGS 就先尝试自动重绑（摘掉再写回，触发系统重新绑定）
                    val rebound = AccessibilityHealth.tryRebind(app)
                    CaptureHealthNotifier.notifyUnavailable(
                        app,
                        "无障碍开关还开着，但服务已停止运行，付款后不会自动记账" +
                            if (rebound) "（已尝试自动重新开启）" else ""
                    )
                    val lastPrompt = prefs.getLong(KEY_LAST_UNBOUND_PROMPT, 0L)
                    if (now - lastPrompt >= PROMPT_INTERVAL_MS) {
                        prefs.edit().putLong(KEY_LAST_UNBOUND_PROMPT, now).apply()
                        A11yAlertBus.publish(
                            AccessibilityAnomaly(
                                title = "无障碍开关还开着，但服务已失效",
                                detail = "系统设置里无障碍开关是开的，但识屏服务其实没有在运行" +
                                    "（多半是 App 被系统清理后没有自动重新绑定）。" +
                                    if (rebound) "\n已尝试自动重新开启；若稍后仍不生效，请手动重开一次。" else "",
                                advice = "点「去开启」进系统无障碍页，把「少花点儿」关掉再重新打开一次；" +
                                    "反复出现请把本 App 加入电池白名单 / 允许后台运行。",
                                signature = "watchdog:unbound:${guide.accessibilityLastConnectedAt()}:" +
                                    "${guide.accessibilityLastDisconnectedAt()}"
                            )
                        )
                        CaptureLog.forceInfo(
                            app, "A11Y",
                            "守护检测到无障碍开关开着但服务未运行，已发布全局提示 rebound=$rebound"
                        )
                    }
                    return
                }
                // 系统开关仍是开：不把「长时间无事件 / 息屏」当成服务已关闭。
                // 点「去开启」从系统设置返回后也会走到这里，顺手撤掉此前的误报通知。
                CaptureHealthNotifier.clear(app)
                return
            }
            if (!guide.accessibilityServiceEverConnected()) {
                // 自动化开着但从没连上过：不是「被系统关掉」，而是根本没授权
                CaptureHealthNotifier.notifyUnavailable(
                    app, "无障碍识屏还没开启，付款后不会自动记账"
                )
                return
            }

            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val lastPrompt = prefs.getLong(KEY_LAST_PROMPT, 0L)

            if (AccessibilityHealth.tryRestore(app)) {
                // 写回后读回验证：vivo 会写回后再次撤销，不验证就误以为恢复成功
                val restored = runCatching { guide.isAccessibilityEnabled() }.getOrDefault(false)
                val fails = prefs.getInt(KEY_RESTORE_FAILS, 0)
                if (restored) {
                    prefs.edit().putInt(KEY_RESTORE_FAILS, 0).apply()
                    // v1.5.2：自动恢复成功要撤掉误报通知 + 清掉待弹事件，
                    // 并让用户知道「被系统关掉过、已经自动恢复」，不再一头雾水。
                    CaptureHealthNotifier.clear(app)
                    A11yAlertBus.clear()
                    if (prefs.getLong(KEY_LAST_PROMPT, 0L) > 0L) {
                        prefs.edit().putLong(KEY_LAST_PROMPT, 0L).apply()
                        runCatching {
                            android.widget.Toast.makeText(
                                app, "无障碍被系统关掉过，已自动恢复，识屏可以继续用",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    CaptureLog.forceInfo(app, "A11Y", "守护检查：无障碍授权恢复成功")
                } else {
                    val next = fails + 1
                    prefs.edit().putInt(KEY_RESTORE_FAILS, next).apply()
                    CaptureLog.force(
                        app, "A11Y",
                        "守护写回授权后系统再次撤销（第 $next 次）：需关闭高级保护模式 / " +
                            "检查受限设置 / 用 Shizuku 或 Shevery 锁定服务"
                    )
                    if (next >= 3 && now - lastPrompt >= PROMPT_INTERVAL_MS) {
                        prefs.edit().putLong(KEY_LAST_PROMPT, now).apply()
                        showPrompt(
                            app, guide,
                            "系统反复撤销无障碍授权",
                            "自动恢复已尝试 $next 次仍被撤销。请到 设置 → 安全 关闭「高级保护模式」，" +
                                "确认「允许受限设置」已开；仍不行需要用 Shizuku / Shevery 锁定本服务。"
                        )
                    }
                    // v1.3.8：写回失败同样要落到通知栏——用户不进 App 也能看到识屏坏了
                    CaptureHealthNotifier.notifyUnavailable(
                        app,
                        "无障碍识屏被系统反复关闭（已尝试自动恢复 $next 次），付款后不会自动记账"
                    )
                }
                return
            }

            // v1.3.8：识屏确实不可用 → 先保证通知栏有一条（内部 30 分钟节流），
            // 再考虑轻卡片的 10 分钟节流。轻卡片只在 App 前台可见，而「识屏坏了」
            // 往往是用户在其他 App 里付完款才发现的。
            CaptureHealthNotifier.notifyUnavailable(
                app, "无障碍识屏被系统关闭了，付款后不会自动记账"
            )
            // v1.4.7：首次关闭立即提示（lastPrompt 初值 0 → now-0 远大于节流窗口），
            // 只有 10 分钟内重复关闭才跳过，避免反复打扰。
            if (now - lastPrompt < PROMPT_INTERVAL_MS) return
            prefs.edit().putLong(KEY_LAST_PROMPT, now).apply()
            showPrompt(
                app, guide,
                "无障碍服务被系统关闭了",
                "自动记账已暂停。点「去开启」回到系统无障碍页重新打开；" +
                    "若反复被关，跑一次 scripts/android_unlock_accessibility.sh restore 让守护自动恢复。"
            )
            }
        }

        /**
         * v1.6.0：无障碍服务重新连上后清掉提示节流，下次再失效能立刻提醒。
         * 由 [PaymentAccessibilityService.onServiceConnected] 调用。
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

        /**
         * v1.4.7：改为发布 [A11yAlertBus] 全局事件，由 MainActivity 用系统 AlertDialog 弹出。
         * 旧实现用 OverlayVerifyView.showConfirm，而 canShow() 在「服务已关闭」时必为 false
         * （除非用户额外开了悬浮窗权限），导致轻卡片结构性弹不出来。系统 AlertDialog
         * 不需要无障碍窗口 / 悬浮窗权限，也不受后台启动 Activity 限制。
         */
        private fun showPrompt(
            app: Context,
            guide: PermissionGuide,
            title: String,
            detail: String
        ) {
            // v1.5.2：发布前复核一次实时开关。检测 → 标记 → 弹窗之间用户可能刚从系统设置
            // 回来把开关打开，此时必须撤销本次误报，不能让用户看到「已是开启还提醒关闭」。
            if (guide.isAccessibilityEnabled()) {
                CaptureHealthNotifier.clear(app)
                CaptureLog.forceInfo(app, "A11Y", "守护展示前复核：系统开关已开启，丢弃本次关闭提示")
                return
            }
            val anomaly = AccessibilityAnomaly(
                title = title,
                detail = detail,
                advice = "点「去开启」重新授权；若反复被关请按引导关闭高级保护模式 / 允许受限设置。",
                signature = "watchdog:$title:${guide.isAccessibilityEnabled()}"
            )
            A11yAlertBus.publish(anomaly)
            runCatching { AccessibilityHealth.markReported(app, anomaly) }
            CaptureLog.forceInfo(app, "A11Y", "守护检测到无障碍开关被关闭，已发布全局提示事件 title=$title")
        }
    }
}

/** 惰性依赖：不用 @AndroidEntryPoint 字段注入，避免宿主服务启动期依赖异常。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WatchdogEntryPoint {
    fun permissionGuide(): PermissionGuide
}
