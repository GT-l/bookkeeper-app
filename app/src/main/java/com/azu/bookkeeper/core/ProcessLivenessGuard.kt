package com.azu.bookkeeper.core

import android.content.Context
import com.azu.bookkeeper.automation.runtime.ExitCategory
import com.azu.bookkeeper.automation.runtime.ProcessExitDiagnostics
import com.azu.bookkeeper.automation.runtime.ProcessExitRecord

/**
 * 冷启动时给用户看的上次退出结论。心跳只作辅助证据，系统退出记录才是权威来源。
 */
data class ProcessExitNotice(
    val lastBeatAt: Long,
    val exit: ProcessExitRecord?,
    val heartbeatStale: Boolean,
    val title: String,
    val detail: String
)

/**
 * 真机问题：夜间系统把进程杀掉，用户第二天点开 App 观感上像重启，
 * 但没有走完整的重启复查流程，必须强杀再进一次才会判定「无障碍被关闭」。
 *
 * 解法：
 * - 自动化开着的每一分钟写一次心跳（[beat]），放进 SharedPreferences；
 * - 用户主动关自动化 / 关服务时清心跳（[clear]），不算「被杀」；
 * - App 冷启动（[BookkeeperApp]）读心跳：开关开着 + 心跳存在 + 距上次心跳超过 [STALE_MS]
 *   → 判定为被系统杀死，标记待复查（[markKilled]）；
 * - [MainActivity] 启动时消费标记（[consumeKillNotice]），当场跑一次无障碍复查并
 *   弹「后台被系统清理，已自动恢复」提示，不需要用户强杀再进一次。
 *
 * 为什么不用 START_STICKY / 常驻通知判断：部分 ROM 压制 sticky 重建、通知常被折叠，
 * 两者都靠不住；心跳是进程自己写的、唯一可信的「我刚才还活着」证据。
 * 不写时间戳以外的信息，不涉及账单内容，不联网。
 */
object ProcessLivenessGuard {

    private const val PREFS = "process_liveness"
    private const val KEY_LAST_BEAT_AT = "last_beat_at"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_KILLED_PENDING = "killed_pending"
    private const val KEY_LAST_STALE = "last_heartbeat_stale"

    /**
     * 心跳间隔 60s。
     *
     * v1.5.8：STALE 从 3 分钟提到 10 小时。旧值 3 分钟在真机上会误报——
     * Doze 深度睡眠 / 用户长时间不用时 Handler 与前台服务 tick 都会停，
     * 几小时不写心跳完全正常；次日冷启动时 now-lastBeat 远超 3 分钟，
     * 被误判为「夜间被系统杀死」，反复弹「后台被清理过」。
     * 10 小时阈值只捕获「确实隔了整个夜晚都没活过」的真被杀，
     * 避免把正常的长时间息屏当成被杀。真正的服务消失由 keepalive 自检 +
     * 无障碍守护各自兜底，不依赖这个提示。
     */
    const val BEAT_INTERVAL_MS = 60_000L
    const val STALE_MS = 10L * 60L * 60L * 1000L

    /** 自动化开启 / 服务成功进入前台时调用。 */
    fun setEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit().putBoolean(KEY_ENABLED, enabled)
        if (!enabled) {
            editor.remove(KEY_LAST_BEAT_AT).putBoolean(KEY_KILLED_PENDING, false)
        }
        editor.apply()
    }

    /** 服务存活期间周期性写心跳；失败静默。 */
    fun beat(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_BEAT_AT, nowMs).apply()
        }
    }

    /**
     * App 冷启动检测（阶段 A 整改）。
     *
     * 旧实现：心跳超时 → 直接判定「被系统杀死」。深度休眠 / Doze / 改系统时间 / 重启 /
     * 覆盖安装都会让心跳停，这是误报来源。
     *
     * 现在：先读系统退出记录（API 30+）作为权威证据；心跳超时只作辅助证据，
     * 没有系统记录时只标记「心跳中断（原因未知）」，不谎称系统杀进程。
     * 返回 true 表示「有需要告知用户的异常退出」，具体结论由 [consumeExitNotice] 给出。
     */
    fun onColdStart(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_ENABLED, false)
        val lastBeat = prefs.getLong(KEY_LAST_BEAT_AT, 0L)
        val exit = runCatching { ProcessExitDiagnostics.onProcessStart(app) }.getOrNull()
        val heartbeatStale = wasKilledBySystem(enabled, lastBeat, nowMs)
        val exitActionable = exit != null && (exit.systemInitiated ||
            exit.category == ExitCategory.JAVA_CRASH ||
            exit.category == ExitCategory.NATIVE_CRASH ||
            exit.category == ExitCategory.ANR ||
            exit.category == ExitCategory.USER_STOPPED)
        val pending = exitActionable || (enabled && heartbeatStale && exit == null)
        if (pending) {
            prefs.edit()
                .putBoolean(KEY_KILLED_PENDING, true)
                .putBoolean(KEY_LAST_STALE, heartbeatStale)
                .apply()
        }
        return pending
    }

    /** UI 消费一次性标记：读过即清，避免每次 onResume 都弹。 */
    fun consumeKillNotice(context: Context): Long? {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_KILLED_PENDING, false)) return null
        val lastBeat = prefs.getLong(KEY_LAST_BEAT_AT, 0L)
        prefs.edit().putBoolean(KEY_KILLED_PENDING, false).apply()
        return lastBeat
    }

    /**
     * 消费标记并给出诚实结论：系统退出记录优先；无记录时说明「心跳中断、原因未知」，
     * 不再统一显示「后台被系统清理过」。
     */
    fun consumeExitNotice(context: Context): ProcessExitNotice? {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_KILLED_PENDING, false)) return null
        val lastBeat = prefs.getLong(KEY_LAST_BEAT_AT, 0L)
        val stale = prefs.getBoolean(KEY_LAST_STALE, false)
        prefs.edit().putBoolean(KEY_KILLED_PENDING, false).apply()
        val exit = ProcessExitDiagnostics.lastExit(app)
        val (title, detail) = when {
            exit != null -> {
                val crashLike = ProcessExitClassifierCompat.isCrashLike(exit.category)
                val t = when {
                    crashLike -> "上次是异常退出：${exit.category.label}"
                    exit.category == ExitCategory.LOW_MEMORY -> "上次被系统低内存回收"
                    exit.category == ExitCategory.USER_STOPPED -> "上次由用户主动停止"
                    exit.category == ExitCategory.PERMISSION_CHANGE -> "上次因权限变化被系统结束"
                    exit.category == ExitCategory.APP_UPDATE -> "上次因应用更新被系统结束"
                    else -> "上次退出原因：${exit.category.label}"
                }
                t to (exit.summary() + (if (exit.description.isNotBlank()) "\n系统描述：${exit.description.take(120)}" else ""))
            }
            stale -> "上次进程心跳中断（原因未知）" to
                "没有取得系统退出记录（可能为深度休眠/Doze 暂停心跳、设备重启或 Android 8~10 无退出原因接口）。" +
                "心跳只作辅助证据，不能认定为系统杀进程；当前已重新核对运行状态。"
            else -> "上次退出原因未知" to "没有取得系统退出记录。"
        }
        return ProcessExitNotice(lastBeat, exit, stale, title, detail)
    }

    /**
     * 纯函数判据：心跳是否超时。**只表示心跳中断这一事实**，不直接等于「系统杀进程」；
     * 最终退出原因以 [ProcessExitDiagnostics] 的系统记录为准。保留原函数名兼容既有单测。
     */
    fun wasKilledBySystem(enabled: Boolean, lastBeatAtMs: Long, nowMs: Long): Boolean =
        enabled && lastBeatAtMs > 0L && nowMs - lastBeatAtMs > STALE_MS

    /** 兼容包装：避免在 core 包直接依赖 automation.runtime 的扩展判断。 */
    private object ProcessExitClassifierCompat {
        fun isCrashLike(c: ExitCategory): Boolean =
            c == ExitCategory.JAVA_CRASH || c == ExitCategory.NATIVE_CRASH ||
                c == ExitCategory.ANR || c == ExitCategory.INIT_FAILURE
    }
}
