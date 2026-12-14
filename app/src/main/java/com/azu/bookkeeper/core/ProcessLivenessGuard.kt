package com.azu.bookkeeper.core

import android.content.Context

/**
 * v1.5.4：进程存活心跳 + 「被系统静默杀死」检测。
 *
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

    /** 心跳间隔 60s；超过 3 分钟没心跳视为进程被杀（给 Doze 留足余量）。 */
    const val BEAT_INTERVAL_MS = 60_000L
    const val STALE_MS = 3L * 60L * 1000L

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
     * App 冷启动检测。返回 true 表示「上次是开着自动化被系统杀掉的」，
     * 此时标记待复查，并保留心跳供 UI 展示「最后一次存活时间」。
     */
    fun onColdStart(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_ENABLED, false)
        val lastBeat = prefs.getLong(KEY_LAST_BEAT_AT, 0L)
        val killed = wasKilledBySystem(enabled, lastBeat, nowMs)
        if (killed) prefs.edit().putBoolean(KEY_KILLED_PENDING, true).apply()
        return killed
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

    /** 纯函数判据，便于 JVM 单测。 */
    fun wasKilledBySystem(enabled: Boolean, lastBeatAtMs: Long, nowMs: Long): Boolean =
        enabled && lastBeatAtMs > 0L && nowMs - lastBeatAtMs > STALE_MS
}
