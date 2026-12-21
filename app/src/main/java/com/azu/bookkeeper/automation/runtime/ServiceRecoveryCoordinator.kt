package com.azu.bookkeeper.automation.runtime

import android.content.Context
import android.os.Process
import android.os.SystemClock

/** 谁在请求恢复前台服务。 */
enum class RecoveryTrigger { BOOT, ALARM, WORKER, APP_FOREGROUND, USER_ACTION, NOTIFICATION_ACTION }

/** 一次恢复请求的结果。 */
enum class RecoveryOutcome(val label: String) {
    ALREADY_RUNNING("服务已在运行"),
    DEDUPED("短时间内重复请求已合并"),
    USER_DISABLED("用户已关闭自动化，不自动启动"),
    USER_STOPPED("用户主动停止过，不自动重启"),
    BACKOFF("启动失败退避中，稍后重试"),
    MAX_ATTEMPTS("连续失败达到上限，等待用户重新打开 App 或手动重试"),
    START_REQUESTED("已向系统发出启动请求，等待进入前台确认"),
    START_REJECTED_BACKGROUND("系统禁止后台启动前台服务"),
    START_REJECTED_ERROR("启动请求被系统拒绝")
}

/** 启动失败归类（阶段 E）。 */
enum class RecoveryFailureKind(val label: String) {
    BACKGROUND_START_RESTRICTED("系统禁止后台启动"),
    NOTIFICATION("通知异常 / 通知权限"),
    DEPENDENCY_INIT("依赖初始化失败"),
    SERVICE_CRASH("服务运行中崩溃"),
    UNKNOWN("未知原因")
}

data class RecoverySnapshot(
    val consecutiveFailures: Int,
    val nextRetryAtMs: Long,
    val lastAttemptAtMs: Long,
    val userStopped: Boolean,
    val runningConfirmed: Boolean
)

/** 恢复策略纯函数（可 JVM 单测）。 */
object RecoveryPolicy {

    /** 连续失败上限：达到后不再自动重试，等用户重新打开 App 或手动点恢复。 */
    const val MAX_ATTEMPTS = 6

    /** 同一进程内多次恢复入口（开机/闹钟/Worker/回前台）并发去重窗口。 */
    const val DEDUP_WINDOW_MS = 5_000L

    /** 指数退避：1m → 5m → 15m → 30m → 60m（封顶）。 */
    fun backoffMs(failures: Int): Long = when {
        failures <= 0 -> 0L
        failures == 1 -> 60_000L
        failures == 2 -> 5 * 60_000L
        failures == 3 -> 15 * 60_000L
        failures == 4 -> 30 * 60_000L
        else -> 60 * 60_000L
    }

    fun decide(snapshot: RecoverySnapshot, nowMs: Long): RecoveryOutcome = when {
        snapshot.runningConfirmed -> RecoveryOutcome.ALREADY_RUNNING
        snapshot.userStopped -> RecoveryOutcome.USER_STOPPED
        snapshot.lastAttemptAtMs > 0L && nowMs - snapshot.lastAttemptAtMs in 0 until DEDUP_WINDOW_MS ->
            RecoveryOutcome.DEDUPED
        snapshot.consecutiveFailures >= MAX_ATTEMPTS -> RecoveryOutcome.MAX_ATTEMPTS
        nowMs < snapshot.nextRetryAtMs -> RecoveryOutcome.BACKOFF
        else -> RecoveryOutcome.START_REQUESTED
    }

    /** 退避结束后是否允许自动重试（达到上限后只在用户主动操作 / 回前台时放行）。 */
    fun canAutoRetryAfterLimit(failures: Int): Boolean = failures < MAX_ATTEMPTS
}

/**
 * 统一服务恢复协调器（阶段 E）。
 *
 * 旧版问题：
 * 1. BootReceiver / CaptureKeepAliveReceiver / ServiceRestartWorker / MainActivity 各自拉起服务，无去重；
 * 2. 启动失败 3 次后直接把用户的自动化开关设成 false（用户设置被系统限制偷走）；
 * 3. DataStore 的 serviceRunning 持久化值在进程被杀后仍是 true，Worker 读到 true 直接退出；
 * 4. `start()` 返回 true 只代表系统接受了请求，不代表服务真的进了前台；
 * 5. 用户主动停止与 stopService 的语义混在一起。
 *
 * 现在：
 * - 所有恢复入口只调 [requestStart]；
 * - 用户期望（enabled）与服务运行状态彻底分离，失败只进退避，不改 enabled；
 * - 运行确认绑定当前进程会话（Process.getStartUptimeMillis），历史 running 不算数；
 * - 启动请求被接受 ≠ 运行：必须等 [onForegroundConfirmed]。
 */
object ServiceRecoveryCoordinator {

    private const val PREFS = "service_recovery"
    private const val KEY_FAILURES = "consecutive_failures"
    private const val KEY_NEXT_RETRY_AT = "next_retry_at"
    private const val KEY_LAST_ATTEMPT_AT = "last_attempt_at"
    private const val KEY_USER_STOPPED = "user_stopped"
    private const val KEY_RUNNING_SESSION = "running_session_uptime"
    private const val KEY_LAST_OUTCOME = "last_outcome"
    private const val KEY_LAST_FAILURE_KIND = "last_failure_kind"
    private const val KEY_LAST_FAILURE_AT = "last_failure_at"

    private val lock = Any()

    @Volatile
    private var requestInFlight: Boolean = false

    fun snapshot(context: Context): RecoverySnapshot {
        val p = prefs(context)
        return RecoverySnapshot(
            consecutiveFailures = p.getInt(KEY_FAILURES, 0),
            nextRetryAtMs = p.getLong(KEY_NEXT_RETRY_AT, 0L),
            lastAttemptAtMs = p.getLong(KEY_LAST_ATTEMPT_AT, 0L),
            userStopped = p.getBoolean(KEY_USER_STOPPED, false),
            runningConfirmed = isRunningInCurrentProcess(context)
        )
    }

    /** 当前进程会话内是否已确认服务进入前台（历史进程的 running 记录不算）。 */
    fun isRunningInCurrentProcess(context: Context): Boolean {
        val p = prefs(context)
        val session = p.getLong(KEY_RUNNING_SESSION, 0L)
        return session == currentProcessSession() &&
            AutomationRuntimeController.isFgsRunningInProcess()
    }

    fun lastOutcome(context: Context): RecoveryOutcome? = runCatching {
        val name = prefs(context).getString(KEY_LAST_OUTCOME, null) ?: return@runCatching null
        RecoveryOutcome.valueOf(name)
    }.getOrNull()

    fun lastFailureKind(context: Context): RecoveryFailureKind? = runCatching {
        val name = prefs(context).getString(KEY_LAST_FAILURE_KIND, null) ?: return@runCatching null
        RecoveryFailureKind.valueOf(name)
    }.getOrNull()

    fun lastFailureAt(context: Context): Long = prefs(context).getLong(KEY_LAST_FAILURE_AT, 0L)

    /**
     * 所有恢复入口的唯一入口。
     * @param userEnabled 用户是否开启自动记账（由调用方从 DataStore 读；本方法绝不改写它）
     */
    fun requestStart(
        context: Context,
        trigger: RecoveryTrigger,
        userEnabled: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): RecoveryOutcome {
        val app = context.applicationContext
        if (!userEnabled) {
            recordOutcome(app, RecoveryOutcome.USER_DISABLED)
            return RecoveryOutcome.USER_DISABLED
        }
        synchronized(lock) {
            if (requestInFlight) {
                recordOutcome(app, RecoveryOutcome.DEDUPED)
                return RecoveryOutcome.DEDUPED
            }
            val snap = snapshot(app)
            val decision = RecoveryPolicy.decide(snap, nowMs)
            if (decision != RecoveryOutcome.START_REQUESTED) {
                // 达到失败上限时，用户主动触发（打开 App / 点恢复）允许清零重来
                if (decision == RecoveryOutcome.MAX_ATTEMPTS &&
                    (trigger == RecoveryTrigger.APP_FOREGROUND || trigger == RecoveryTrigger.USER_ACTION)
                ) {
                    clearFailures(app)
                    return startLocked(app, trigger, nowMs)
                }
                recordOutcome(app, decision)
                FaultTimeline.record(
                    app, TimelineEvent.RECOVERY_RESULT,
                    "trigger=$trigger outcome=${decision.name}"
                )
                return decision
            }
            return startLocked(app, trigger, nowMs)
        }
    }

    private fun startLocked(app: Context, trigger: RecoveryTrigger, nowMs: Long): RecoveryOutcome {
        requestInFlight = true
        try {
            prefs(app).edit().putLong(KEY_LAST_ATTEMPT_AT, nowMs).apply()
            FaultTimeline.record(app, TimelineEvent.RECOVERY_REQUEST, "trigger=$trigger")
            val attempt = com.azu.bookkeeper.automation.service.AutoCaptureForegroundService
                .startDetailed(app)
            val outcome = if (attempt.accepted) {
                // 请求被系统接受 ≠ 已运行：保持 START_REQUESTED，等 onForegroundConfirmed
                RecoveryOutcome.START_REQUESTED
            } else {
                val kind = classifyStartError(attempt.errorClassName, attempt.errorMessage)
                recordFailure(app, kind, nowMs)
                if (kind == RecoveryFailureKind.BACKGROUND_START_RESTRICTED) {
                    RecoveryOutcome.START_REJECTED_BACKGROUND
                } else {
                    RecoveryOutcome.START_REJECTED_ERROR
                }
            }
            recordOutcome(app, outcome)
            FaultTimeline.record(
                app, TimelineEvent.RECOVERY_RESULT,
                "trigger=$trigger outcome=${outcome.name}" +
                    if (attempt.errorClassName.isNullOrBlank()) "" else " err=${attempt.errorClassName}"
            )
            return outcome
        } finally {
            requestInFlight = false
        }
    }

    /** 纯函数：把 startForegroundService 抛出的异常归类。 */
    fun classifyStartError(errorClassName: String?, errorMessage: String?): RecoveryFailureKind {
        val name = errorClassName.orEmpty()
        val msg = errorMessage.orEmpty()
        return when {
            name.contains("ForegroundServiceStartNotAllowedException") ||
                msg.contains("not allowed to start service", ignoreCase = true) ||
                msg.contains("ForegroundServiceStartNotAllowed", ignoreCase = true) ->
                RecoveryFailureKind.BACKGROUND_START_RESTRICTED
            name.contains("SecurityException") && msg.contains("notification", ignoreCase = true) ->
                RecoveryFailureKind.NOTIFICATION
            name.contains("SecurityException") -> RecoveryFailureKind.BACKGROUND_START_RESTRICTED
            else -> RecoveryFailureKind.UNKNOWN
        }
    }

    /** 服务真正进入前台后调用（startForeground 成功之后）。 */
    fun onForegroundConfirmed(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        synchronized(lock) {
            prefs(app).edit()
                .putInt(KEY_FAILURES, 0)
                .putLong(KEY_NEXT_RETRY_AT, 0L)
                .putLong(KEY_RUNNING_SESSION, currentProcessSession())
                .putString(KEY_LAST_OUTCOME, RecoveryOutcome.ALREADY_RUNNING.name)
                .apply()
        }
        AutomationRuntimeController.setFgsRunning(true)
        FaultTimeline.record(app, TimelineEvent.FGS_START, "confirmed session=${currentProcessSession()}")
    }

    /** 服务启动失败（startForeground 抛异常 / 依赖初始化失败）。 */
    fun onStartFailure(
        context: Context,
        kind: RecoveryFailureKind,
        detail: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val app = context.applicationContext
        recordFailure(app, kind, nowMs)
        FaultTimeline.record(
            app, TimelineEvent.FGS_STOP,
            "start failed kind=${kind.name} ${detail.take(80)}"
        )
    }

    /** 用户主动关闭自动化 / 通知栏停止：之后不得自动重启，直到用户重新开启。 */
    fun onUserStopped(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            prefs(app).edit()
                .putBoolean(KEY_USER_STOPPED, true)
                .putLong(KEY_RUNNING_SESSION, 0L)
                .putLong(KEY_NEXT_RETRY_AT, 0L)
                .putInt(KEY_FAILURES, 0)
                .putString(KEY_LAST_OUTCOME, RecoveryOutcome.USER_STOPPED.name)
                .apply()
        }
        AutomationRuntimeController.setFgsRunning(false)
        FaultTimeline.record(app, TimelineEvent.FGS_STOP, "user stopped")
    }

    /** 用户重新开启自动化：清掉 userStopped 与失败计数。 */
    fun onUserEnabled(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            prefs(app).edit()
                .putBoolean(KEY_USER_STOPPED, false)
                .putInt(KEY_FAILURES, 0)
                .putLong(KEY_NEXT_RETRY_AT, 0L)
                .apply()
        }
    }

    /** 服务正常销毁（非用户主动停止）：标记本进程不再运行，交给下一次恢复请求判定。 */
    fun onForegroundStopped(context: Context) {
        val app = context.applicationContext
        prefs(app).edit().putLong(KEY_RUNNING_SESSION, 0L).apply()
        AutomationRuntimeController.setFgsRunning(false)
        FaultTimeline.record(app, TimelineEvent.FGS_STOP, "destroyed")
    }

    /** 冷启动 / 回到前台对账：清掉上一进程会话的 running 痕迹，再按需恢复。 */
    fun reconcile(context: Context, userEnabled: Boolean): RecoveryOutcome {
        val app = context.applicationContext
        val p = prefs(app)
        if (p.getLong(KEY_RUNNING_SESSION, 0L) != currentProcessSession()) {
            p.edit().putLong(KEY_RUNNING_SESSION, 0L).apply()
            AutomationRuntimeController.setFgsRunning(false)
        }
        if (!userEnabled) {
            recordOutcome(app, RecoveryOutcome.USER_DISABLED)
            return RecoveryOutcome.USER_DISABLED
        }
        return requestStart(app, RecoveryTrigger.APP_FOREGROUND, userEnabled = true)
    }

    private fun recordFailure(app: Context, kind: RecoveryFailureKind, nowMs: Long) {
        val p = prefs(app)
        val next = p.getInt(KEY_FAILURES, 0) + 1
        p.edit()
            .putInt(KEY_FAILURES, next)
            .putLong(KEY_NEXT_RETRY_AT, nowMs + RecoveryPolicy.backoffMs(next))
            .putString(KEY_LAST_FAILURE_KIND, kind.name)
            .putLong(KEY_LAST_FAILURE_AT, nowMs)
            .putLong(KEY_RUNNING_SESSION, 0L)
            .apply()
    }

    private fun clearFailures(app: Context) {
        prefs(app).edit()
            .putInt(KEY_FAILURES, 0)
            .putLong(KEY_NEXT_RETRY_AT, 0L)
            .apply()
    }

    private fun recordOutcome(app: Context, outcome: RecoveryOutcome) {
        prefs(app).edit().putString(KEY_LAST_OUTCOME, outcome.name).apply()
    }

    private fun currentProcessSession(): Long = runCatching {
        Process.getStartUptimeMillis().takeIf { it > 0L } ?: SystemClock.uptimeMillis()
    }.getOrDefault(SystemClock.uptimeMillis())

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
