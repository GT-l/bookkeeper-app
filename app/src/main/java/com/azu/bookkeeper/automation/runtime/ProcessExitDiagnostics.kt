package com.azu.bookkeeper.automation.runtime

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.azu.bookkeeper.BuildConfig
import com.azu.bookkeeper.core.CaptureLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 进程退出原因分类（阶段 A）。
 *
 * 为什么要有它：旧版把「心跳超时」直接当成「被系统杀死」，把「系统回收」「Java 崩溃」
 * 「Native 崩溃」「ANR」「权限撤销」「应用更新」全糊成一句「被系统清理过」。
 * 诊断必须基于系统给的退出记录（API 30+ 的 ActivityManager.getHistoricalProcessExitReasons），
 * 心跳只能当辅助证据；拿不到记录时如实说「不知道」，不编原因。
 */
enum class ExitCategory(val label: String) {
    JAVA_CRASH("Java 崩溃"),
    NATIVE_CRASH("Native 崩溃"),
    ANR("无响应（ANR）"),
    LOW_MEMORY("低内存回收"),
    USER_STOPPED("用户主动停止"),
    SELF_EXIT("应用主动退出"),
    PERMISSION_CHANGE("权限变化"),
    APP_UPDATE("应用更新"),
    INIT_FAILURE("初始化失败"),
    SYSTEM_SIGNAL("系统信号终止"),
    DEPENDENCY_DIED("依赖进程死亡"),
    FROZEN("系统冻结"),
    UNKNOWN("未知原因")
}

/** 一条系统进程退出记录（已脱敏，不含账单与屏幕内容）。 */
data class ProcessExitRecord(
    val category: ExitCategory,
    val reasonCode: Int,
    val status: Int,
    val description: String,
    val importance: Int,
    val pssKb: Int,
    val rssKb: Int,
    val processName: String,
    val pid: Int,
    val exitTimeMs: Long,
    val appVersion: String,
    /** 采集时刻当前进程的启动时间（墙钟），用于判断这条记录是否属于本次故障。 */
    val collectedAtProcessStartMs: Long,
    val dedupKey: String
) {
    /** 是否属于「系统主动回收/终止」这类非崩溃退出。 */
    val systemInitiated: Boolean
        get() = category == ExitCategory.LOW_MEMORY ||
            category == ExitCategory.SYSTEM_SIGNAL ||
            category == ExitCategory.FROZEN ||
            category == ExitCategory.PERMISSION_CHANGE ||
            category == ExitCategory.APP_UPDATE

    fun summary(): String {
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        return buildString {
            append(category.label)
            append(" · ")
            append(fmt.format(Date(exitTimeMs)))
            append(" · pid=").append(pid)
            if (status != 0) append(" · status=").append(status)
            if (importance != 0) append(" · importance=").append(importance)
            if (pssKb > 0) append(" · PSS=").append(pssKb).append("KB")
            if (rssKb > 0) append(" · RSS=").append(rssKb).append("KB")
        }
    }
}

/**
 * 纯函数分类器：不碰 Android 框架，可在 JVM 单测里覆盖每个 reason 分支。
 *
 * 数值常量与 android.app.ActivityManager / ApplicationExitInfo 的 REASON_* 一致
 * （API 30 起稳定，不随版本变）。这里自己声明是为了让单测不依赖 android.jar stub。
 */
object ProcessExitClassifier {

    const val REASON_UNKNOWN = 0
    const val REASON_EXIT_SELF = 1
    const val REASON_SIGNALED = 2
    const val REASON_LOW_MEMORY = 3
    const val REASON_CRASH = 4
    const val REASON_CRASH_NATIVE = 5
    const val REASON_ANR = 6
    const val REASON_INITIALIZATION_FAILURE = 7
    const val REASON_PERMISSION_CHANGE = 8
    const val REASON_USER_REQUESTED = 9
    const val REASON_USER_STOPPED = 10
    const val REASON_DEPENDENCY_DIED = 11
    const val REASON_OTHER = 12
    const val REASON_FREEZER = 13
    const val REASON_PACKAGE_STATE_CHANGE = 14
    const val REASON_PACKAGE_UPDATED = 15

    fun classify(reasonCode: Int, status: Int, description: String?, importance: Int): ExitCategory {
        val desc = description.orEmpty().lowercase(Locale.ROOT)
        return when (reasonCode) {
            REASON_CRASH -> {
                // ANR 有时以 Java 崩溃形态上报（Application Not Responding 异常）
                if (desc.contains("anr") || desc.contains("not responding")) ExitCategory.ANR
                else ExitCategory.JAVA_CRASH
            }
            REASON_CRASH_NATIVE -> ExitCategory.NATIVE_CRASH
            REASON_ANR -> ExitCategory.ANR
            REASON_LOW_MEMORY -> ExitCategory.LOW_MEMORY
            REASON_USER_REQUESTED, REASON_USER_STOPPED -> ExitCategory.USER_STOPPED
            REASON_PERMISSION_CHANGE -> ExitCategory.PERMISSION_CHANGE
            REASON_INITIALIZATION_FAILURE -> ExitCategory.INIT_FAILURE
            REASON_SIGNALED -> ExitCategory.SYSTEM_SIGNAL
            REASON_EXIT_SELF -> ExitCategory.SELF_EXIT
            REASON_DEPENDENCY_DIED -> ExitCategory.DEPENDENCY_DIED
            REASON_FREEZER -> ExitCategory.FROZEN
            REASON_PACKAGE_UPDATED, REASON_PACKAGE_STATE_CHANGE -> ExitCategory.APP_UPDATE
            REASON_OTHER, REASON_UNKNOWN -> ExitCategory.UNKNOWN
            else -> ExitCategory.UNKNOWN
        }
    }

    /** 去重键：同一进程同一 pid 同一退出时刻同一原因只报一次。 */
    fun dedupKey(processName: String, pid: Int, exitTimeMs: Long, reasonCode: Int): String =
        "$processName|$pid|$exitTimeMs|$reasonCode"

    /** 退出记录是否属于「崩溃类」（需要给用户/开发者更强提示）。 */
    fun isCrashLike(category: ExitCategory): Boolean =
        category == ExitCategory.JAVA_CRASH ||
            category == ExitCategory.NATIVE_CRASH ||
            category == ExitCategory.ANR ||
            category == ExitCategory.INIT_FAILURE

    /** 心跳中断 + 无退出记录时的诚实结论：不把心跳超时直接判成系统杀进程。 */
    fun describeWithoutSystemRecord(heartbeatStale: Boolean, processAgeMs: Long): String =
        if (!heartbeatStale) {
            "未发现异常退出记录"
        } else {
            "未取得系统退出记录（可能为深度休眠/Doze 暂停心跳、设备重启、覆盖安装，" +
                "或 Android 8~10 无退出原因接口）；心跳中断仅作辅助证据，当前进程已运行 " +
                "${processAgeMs / 1000} 秒，不能据此认定为系统杀进程"
        }
}

/**
 * 系统退出记录采集（API 30+）。API 26~29 诚实降级：只返回空列表并说明原因，
 * 不伪造「系统杀进程」结论。
 */
object ProcessExitDiagnostics {

    private const val PREFS = "process_exit_diag"
    private const val KEY_LAST_SEEN_KEY = "last_seen_dedup_key"
    private const val KEY_LAST_SEEN_AT = "last_seen_exit_at"
    private const val KEY_PROCESS_START_WALL = "process_start_wall"
    private const val KEY_LAST_SUMMARY = "last_summary"
    private const val KEY_LAST_CATEGORY = "last_category"
    private const val KEY_LAST_DEDUP = "last_dedup"
    private const val KEY_LAST_TIME = "last_time"
    private const val KEY_LAST_REASON = "last_reason"
    private const val KEY_LAST_STATUS = "last_status"
    private const val KEY_LAST_DESC = "last_desc"
    private const val KEY_LAST_IMPORTANCE = "last_importance"
    private const val KEY_LAST_PSS = "last_pss"
    private const val KEY_LAST_RSS = "last_rss"
    private const val KEY_LAST_PROCESS = "last_process"
    private const val KEY_LAST_PID = "last_pid"

    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** 记录本次进程启动墙钟（Application.onCreate 最早调用）。 */
    fun markProcessStart(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            prefs(context).edit().putLong(KEY_PROCESS_START_WALL, nowMs).apply()
        }
    }

    fun processStartWallMs(context: Context): Long = runCatching {
        prefs(context).getLong(KEY_PROCESS_START_WALL, 0L)
    }.getOrDefault(0L)

    /** 当前进程已运行毫秒（单调时钟，不受用户改系统时间影响）。 */
    fun currentProcessAgeMs(): Long = runCatching {
        SystemClock.uptimeMillis() - Process.getStartUptimeMillis()
    }.getOrDefault(0L)

    /**
     * 读取历史退出记录（最多 [max] 条，按时间倒序）。
     * API < 30 或系统拒绝时返回空列表，不抛异常。
     */
    fun collect(context: Context, max: Int = 8): List<ProcessExitRecord> {
        if (!supported()) return emptyList()
        return runCatching {
            val app = context.applicationContext
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return@runCatching emptyList()
            val raw = am.getHistoricalProcessExitReasons(app.packageName, 0, max.coerceIn(1, 32))
            val startWall = processStartWallMs(app)
            val selfPid = Process.myPid()
            val version = runCatching { BuildConfig.VERSION_NAME }.getOrDefault("unknown")
            raw.mapNotNull { info ->
                runCatching {
                    val pid = info.pid
                    val exitAt = info.timestamp
                    // 当前进程自己的 pid 不可能是历史退出；防御性过滤
                    if (pid == selfPid && exitAt > startWall && startWall > 0L) return@runCatching null
                    val reason = info.reason
                    val status = info.status
                    val description = info.description.orEmpty().take(240)
                    val category = ProcessExitClassifier.classify(
                        reason, status, description, info.importance
                    )
                    ProcessExitRecord(
                        category = category,
                        reasonCode = reason,
                        status = status,
                        description = description,
                        importance = info.importance,
                        pssKb = (info.pss / 1024L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                        rssKb = (info.rss / 1024L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                        processName = info.processName.orEmpty().ifBlank { app.packageName },
                        pid = pid,
                        exitTimeMs = exitAt,
                        appVersion = version,
                        collectedAtProcessStartMs = startWall,
                        dedupKey = ProcessExitClassifier.dedupKey(
                            info.processName.orEmpty().ifBlank { app.packageName },
                            pid, exitAt, reason
                        )
                    )
                }.getOrNull()
            }.sortedByDescending { it.exitTimeMs }
        }.getOrDefault(emptyList())
    }

    /**
     * 只返回「此前没报过」的新退出记录，并更新已读游标。
     * 历史退出记录与当前故障无关，重复启动时不能反复报告同一故障。
     */
    fun collectNew(context: Context, max: Int = 8): List<ProcessExitRecord> {
        val app = context.applicationContext
        val p = prefs(app)
        val lastKey = p.getString(KEY_LAST_SEEN_KEY, "").orEmpty()
        val lastAt = p.getLong(KEY_LAST_SEEN_AT, 0L)
        val all = collect(app, max)
        val fresh = all.filter { rec ->
            rec.exitTimeMs > lastAt || (rec.exitTimeMs == lastAt && rec.dedupKey != lastKey)
        }.filter { it.dedupKey != lastKey }
        if (fresh.isNotEmpty()) {
            val newest = fresh.first()
            p.edit()
                .putString(KEY_LAST_SEEN_KEY, newest.dedupKey)
                .putLong(KEY_LAST_SEEN_AT, maxOf(lastAt, newest.exitTimeMs))
                .apply()
        }
        return fresh
    }

    /** 最近一次已知退出记录（持久化，供诊断页直接展示）。 */
    fun lastExit(context: Context): ProcessExitRecord? {
        val p = prefs(context)
        val cat = p.getString(KEY_LAST_CATEGORY, null) ?: return null
        val category = runCatching { ExitCategory.valueOf(cat) }.getOrNull() ?: return null
        val time = p.getLong(KEY_LAST_TIME, 0L)
        if (time <= 0L) return null
        return ProcessExitRecord(
            category = category,
            reasonCode = p.getInt(KEY_LAST_REASON, -1),
            status = p.getInt(KEY_LAST_STATUS, 0),
            description = p.getString(KEY_LAST_DESC, "").orEmpty(),
            importance = p.getInt(KEY_LAST_IMPORTANCE, 0),
            pssKb = p.getInt(KEY_LAST_PSS, 0),
            rssKb = p.getInt(KEY_LAST_RSS, 0),
            processName = p.getString(KEY_LAST_PROCESS, "").orEmpty(),
            pid = p.getInt(KEY_LAST_PID, 0),
            exitTimeMs = time,
            appVersion = runCatching { BuildConfig.VERSION_NAME }.getOrDefault("unknown"),
            collectedAtProcessStartMs = processStartWallMs(context),
            dedupKey = p.getString(KEY_LAST_DEDUP, "").orEmpty()
        )
    }

    private fun persistLast(context: Context, rec: ProcessExitRecord) {
        prefs(context).edit()
            .putString(KEY_LAST_CATEGORY, rec.category.name)
            .putInt(KEY_LAST_REASON, rec.reasonCode)
            .putInt(KEY_LAST_STATUS, rec.status)
            .putString(KEY_LAST_DESC, rec.description)
            .putInt(KEY_LAST_IMPORTANCE, rec.importance)
            .putInt(KEY_LAST_PSS, rec.pssKb)
            .putInt(KEY_LAST_RSS, rec.rssKb)
            .putString(KEY_LAST_PROCESS, rec.processName)
            .putInt(KEY_LAST_PID, rec.pid)
            .putLong(KEY_LAST_TIME, rec.exitTimeMs)
            .putString(KEY_LAST_SUMMARY, rec.summary())
            .putString(KEY_LAST_DEDUP, rec.dedupKey)
            .apply()
    }

    /**
     * 冷启动对账：采集新记录 → 持久化最新一条 → 写入故障时间线。
     * 返回最新一条新记录（没有则 null）。整个方法不抛异常。
     */
    fun onProcessStart(context: Context): ProcessExitRecord? = runCatching {
        val app = context.applicationContext
        markProcessStart(app)
        val fresh = collectNew(app)
        val newest = fresh.firstOrNull() ?: return@runCatching null
        persistLast(app, newest)
        FaultTimeline.record(
            app, TimelineEvent.PROCESS_EXIT,
            "${newest.category.label} reason=${newest.reasonCode} status=${newest.status} " +
                "pid=${newest.pid} at=${newest.exitTimeMs}"
        )
        CaptureLog.forceInfo(
            app, "PROC",
            "上次进程退出：${newest.summary()} desc=${newest.description.take(80)}"
        )
        newest
    }.getOrNull()

    /** 诊断页用文本：明确区分「有系统记录」与「无记录（如实说明）」。 */
    fun reportText(context: Context, heartbeatStale: Boolean = false): String = runCatching {
        val app = context.applicationContext
        val sb = StringBuilder()
        sb.appendLine("=== 进程退出诊断 ===")
        sb.appendLine("当前进程 PID：${Process.myPid()} · 已运行 ${currentProcessAgeMs() / 1000} 秒")
        sb.appendLine("系统退出记录接口：${if (supported()) "可用（API ${Build.VERSION.SDK_INT}）" else "不可用（Android 8~10 无此接口）"}")
        val last = lastExit(app)
        if (last != null) {
            sb.appendLine("最近一次退出：${last.summary()}")
            sb.appendLine("  原因码 reason=${last.reasonCode} status=${last.status} importance=${last.importance}")
            if (last.description.isNotBlank()) {
                sb.appendLine("  系统描述：${last.description.take(160)}")
            }
            sb.appendLine("  进程：${last.processName} pid=${last.pid} 版本=${last.appVersion}")
            sb.appendLine("  退出时刻：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(last.exitTimeMs))}")
        } else {
            sb.appendLine("最近一次退出：无系统记录")
        }
        sb.appendLine("结论：${ProcessExitClassifier.describeWithoutSystemRecord(heartbeatStale, currentProcessAgeMs())}")
        val recent = collect(app, 5)
        if (recent.isNotEmpty()) {
            sb.appendLine("--- 最近系统退出记录（最多 5 条）---")
            recent.forEach { sb.appendLine("• ${it.summary()}") }
        }
        sb.toString().trimEnd()
    }.getOrElse { "进程退出诊断生成失败：${it.javaClass.simpleName}: ${it.message}" }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
