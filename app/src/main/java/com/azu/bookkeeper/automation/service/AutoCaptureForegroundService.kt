package com.azu.bookkeeper.automation.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.azu.bookkeeper.R
import com.azu.bookkeeper.automation.verify.VerificationNotifier
import com.azu.bookkeeper.core.Constants
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.core.NotifyGuard
import com.azu.bookkeeper.core.ProcessLivenessGuard
import com.azu.bookkeeper.automation.runtime.AutomationRuntimeController
import com.azu.bookkeeper.automation.runtime.FaultTimeline
import com.azu.bookkeeper.automation.runtime.RecoveryFailureKind
import com.azu.bookkeeper.automation.runtime.ServiceRecoveryCoordinator
import com.azu.bookkeeper.automation.runtime.TimelineEvent
import com.azu.bookkeeper.data.local.datastore.AutomationSettingsDataStore
import com.azu.bookkeeper.data.local.datastore.NotificationDisplayPrefs
import com.azu.bookkeeper.data.local.datastore.NotificationDisplaySettings
import com.azu.bookkeeper.data.local.datastore.NotificationDisplayStyles
import com.azu.bookkeeper.data.local.db.dao.BillDao
import com.azu.bookkeeper.domain.model.QuickCaptureRequest
import com.azu.bookkeeper.domain.model.QuickEntry
import com.azu.bookkeeper.domain.repository.BudgetRepository
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.ui.navigation.AppEntryRouter
import com.azu.bookkeeper.ui.quick.QuickBallToggleActivity
import com.azu.bookkeeper.ui.quick.QuickCaptureLauncher
import com.azu.bookkeeper.ui.quick.QuickScreenCaptureRunner
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Inject
import kotlin.math.max

/** 确保自动化通知渠道存在；服务前台通知与失败降级提示共用同一渠道。 */
private fun ensureAutoCaptureChannel(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    if (manager.getNotificationChannel(Constants.CHANNEL_AUTO_CAPTURE) == null) {
        manager.createNotificationChannel(
            NotificationChannel(
                Constants.CHANNEL_AUTO_CAPTURE,
                context.getString(R.string.notification_channel_auto_capture),
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }
}

/** 常驻通知要展示的数字。全部本地计算，失败时退化为 0 / 空串。 */
data class NotificationSummary(
    val todayFen: Long = 0L,
    val monthFen: Long = 0L,
    val budgetLeftFen: Long = 0L,
    val lastBill: String = "",
    val todayCount: Int = 0
)

data class NotificationPayload(
    val prefs: NotificationDisplayPrefs = NotificationDisplayPrefs(),
    val summary: NotificationSummary = NotificationSummary()
)

/**
 * 自动化常驻前台服务（主架构 §5.4）：
 * API 34+ 只以 specialUse 类型进入前台，避免无投影会话时声明 mediaProjection 被严格 ROM 拒绝；
 * 启动失败时快速失败并写入退避状态，连续失败后自动关闭开关，不依赖 START_STICKY 无限重启。
 *
 * 通知内容不再写死：用户可在「通知栏显示内容」页选样式和要显示的项目。
 */
class AutoCaptureForegroundService : Service() {

    /**
     * 惰性依赖：不用 @AndroidEntryPoint 字段注入。
     * 字段注入发生在 onCreate 之前，DataStore/通知组件任一构造失败，
     * 服务会直接崩在系统调用里——典型表现就是「刚授予通知权限、服务被拉起，App 立刻闪退」。
     * 改为 EntryPoint 按需取，构造失败只影响本次启动（会被 try/catch 转成失败计数）。
     */
    private val deps by lazy {
        EntryPointAccessors.fromApplication(applicationContext, CaptureServiceEntryPoint::class.java)
    }

    private val automationSettings: AutomationSettingsDataStore
        get() = deps.automationSettings()

    private val scope = CoroutineScope(SupervisorJob())

    /** 只有真正进入前台后才置 true；失败路径不写回 running=true。 */
    private var startedSuccessfully = false

    /** 阶段 E：STARTING → RUNNING 的真实确认标记（只有 startForeground 成功后才置 true）。 */
    private var foregroundConfirmed = false

    /**
     * v1.3.2：无障碍守护与通知刷新都挂在本服务上，全 App 只保留这一条常驻通知。
     * 两个周期任务都走主线程 Handler，异常全部 runCatching，绝不影响自动记账主链路。
     */
    private val maintenanceHandler = Handler(Looper.getMainLooper())
    /** v1.4.7：无障碍守护保持 15s（关闭提示要及时）。
     *  v1.4.8：通知摘要刷新降到每 20 轮 / 5 分钟；账单变动有 refreshNow() 主动兜底。 */
    private var maintenanceTicks = 0
    private val maintenanceRunnable = object : Runnable {
        override fun run() {
            // v1.4.8（C-04）：守护检查 / 通知摘要全部下沉 IO，主线程只做调度。
            // v1.4.7 之前 checkNow 在息屏时仍每 15s 写 Settings.Secure / SharedPreferences，
            // 与 B-01 的读屏空转叠加是待机耗电的另一来源。
            val tick = maintenanceTicks++
            // v1.5.8：心跳不再受亮屏门控。旧逻辑把 beat 放进 isScreenInteractive() 里，
            // 整夜息屏一次都不写；3 分钟超时后次日冷启动必然误报「被系统杀死」，
            // 用户反复看到「后台被清理」提示却找不到真正原因。心跳只是写一个 long 到
            // SharedPreferences（apply 异步），开销可忽略，与耗电无关；Doze 深度冻结时
            // Handler 本身会停，那属于系统级限制，由更长的超时阈值覆盖。
            if (tick % (ProcessLivenessGuard.BEAT_INTERVAL_MS / MAINTENANCE_INTERVAL_MS) == 0L) {
                ProcessLivenessGuard.beat(applicationContext)
            }
            if (isScreenInteractive()) {
                scope.launch(Dispatchers.IO) {
                    runCatching { A11yWatchdogService.checkNow(applicationContext) }
                    if (tick % SUMMARY_REFRESH_EVERY_N_TICKS == 0) {
                        runCatching { refreshSummaryNow() }
                    }
                }
            }
            maintenanceHandler.postDelayed(this, MAINTENANCE_INTERVAL_MS)
        }
    }

    /** v1.4.8：息屏时暂停守护检查与摘要刷新，亮屏后自然恢复。 */
    private fun isScreenInteractive(): Boolean = runCatching {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isInteractive ?: true
    }.getOrDefault(true)

    override fun onCreate() {
        super.onCreate()
        createChannel()
        maintenanceHandler.postDelayed(maintenanceRunnable, MAINTENANCE_INTERVAL_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // 通知栏 / 显式 ACTION_STOP：用户主动关闭，语义与 stopService 不同——
                // 必须真正执行状态清理（旧版 stop() 走 stopService，onStartCommand 收不到 ACTION_STOP）
                handleUserStop()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        // 阶段 D/E：先构造轻量纯文本通知，尽快完成 startForeground（Android 8+ 有 5s 时限），
        // RemoteViews 重量级通知与金额聚合随后在 IO 线程替换；通知构建失败时降级到最小通知。
        val lightweight = runCatching { buildLightweightNotification() }.getOrNull()
            ?: runCatching { buildMinimalNotification() }.getOrNull()
        if (lightweight == null) {
            recordStartFailure(RecoveryFailureKind.NOTIFICATION, "build notification failed")
            stopSelf()
            return START_NOT_STICKY
        }
        return try {
            enterForeground(lightweight, intent?.action == ACTION_START_PROJECTION)
            val now = System.currentTimeMillis()
            startedSuccessfully = true
            foregroundConfirmed = true
            // 真正进入前台 = 自动化在跑，开启存活心跳并确认服务运行（绑定当前进程会话）
            ProcessLivenessGuard.setEnabled(applicationContext, true)
            ProcessLivenessGuard.beat(applicationContext, now)
            ServiceRecoveryCoordinator.onForegroundConfirmed(applicationContext, now)
            AutomationRuntimeController.setFgsRunning(true)
            // 状态落盘异步执行：不在 onStartCommand 里 runBlocking 等 DataStore
            scope.launch(Dispatchers.IO) {
                runCatching { automationSettings.markServiceStarted(now) }
                    .onFailure { Timber.w(it, "markServiceStarted failed") }
            }
            // 夜间被系统清后台后的兜底自检（15 分钟一次、不唤醒设备）
            scheduleKeepAlive(applicationContext)
            // 重量级 RemoteViews 通知刷新下沉 IO；失败保持轻量通知，不影响服务
            refreshSummary()
            // 通知栏「识屏记账」由前台服务执行（不拉 Activity 抢焦点）
            if (intent?.action == ACTION_CAPTURE_NOW) {
                runCatching { deps.quickScreenCaptureRunner().start(scope) }
                    .onFailure { Timber.w(it, "quick screen capture start failed") }
            }
            START_STICKY
        } catch (t: Throwable) {
            // 失败状态同步写入 SharedPreferences（RecoveryCoordinator），不阻塞主线程、不崩进程
            val kind = classifyStartThrowable(t)
            recordStartFailure(kind, "${t.javaClass.simpleName}: ${t.message}")
            // 关键：失败返回 NOT_STICKY，切断「stopSelf → 系统立即重建 → 再失败」死循环
            START_NOT_STICKY
        }
    }

    /** 进入前台：API 34+ specialUse（按需叠加 mediaProjection），低版本直接 startForeground。 */
    private fun enterForeground(notification: Notification, needsProjection: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val specialUse = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            val started = if (needsProjection) {
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        Constants.FOREGROUND_SERVICE_ID,
                        notification,
                        specialUse or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    )
                }.isSuccess
            } else {
                false
            }
            if (!started) {
                ServiceCompat.startForeground(
                    this,
                    Constants.FOREGROUND_SERVICE_ID,
                    notification,
                    specialUse
                )
            }
        } else {
            startForeground(Constants.FOREGROUND_SERVICE_ID, notification)
        }
    }

    private fun classifyStartThrowable(t: Throwable): RecoveryFailureKind = when {
        t.javaClass.name.contains("ForegroundServiceStartNotAllowedException") ->
            RecoveryFailureKind.BACKGROUND_START_RESTRICTED
        t is SecurityException -> RecoveryFailureKind.NOTIFICATION
        t is IllegalStateException && t.message.orEmpty().contains("foreground", ignoreCase = true) ->
            RecoveryFailureKind.NOTIFICATION
        else -> RecoveryFailureKind.UNKNOWN
    }

    private fun recordStartFailure(kind: RecoveryFailureKind, detail: String) {
        ServiceRecoveryCoordinator.onStartFailure(applicationContext, kind, detail)
        runCatching {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    automationSettings.setServiceRunning(false)
                    automationSettings.recordServiceStartFailure(System.currentTimeMillis())
                }
            }
        }
        stopSelf()
    }

    /** 用户主动停止：幂等清理，取消关联任务，标记 userStopped，之后不得自动重启。 */
    private fun handleUserStop() {
        ProcessLivenessGuard.setEnabled(applicationContext, false)
        cancelKeepAlive(applicationContext)
        ServiceRecoveryCoordinator.onUserStopped(applicationContext)
        AutomationRuntimeController.setFgsRunning(false)
        scope.cancel()
    }

    override fun onDestroy() {
        runCatching { maintenanceHandler.removeCallbacks(maintenanceRunnable) }
        // 先取消未完成的异步写入，杜绝销毁后继续写库/反向覆盖
        scope.cancel()
        val app = applicationContext
        // 区分 stopService 与 ACTION_STOP：stop() 用 stopService，onStartCommand 收不到 ACTION_STOP，
        // 这里用持久化标记识别「用户主动停止」并执行同等清理。
        val userStopRequested = consumeUserStopRequested(app)
        if (userStopRequested) {
            ProcessLivenessGuard.setEnabled(app, false)
            cancelKeepAlive(app)
            ServiceRecoveryCoordinator.onUserStopped(app)
        } else if (startedSuccessfully) {
            ServiceRecoveryCoordinator.onForegroundStopped(app)
        }
        if (startedSuccessfully) {
            // 不阻塞主线程：用独立 IO 作用域异步落盘（带超时），失败只记日志
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    withTimeoutOrNull(STATE_WRITE_TIMEOUT_MS) {
                        automationSettings.setServiceRunning(false)
                    }
                }.onFailure { Timber.w(it, "setServiceRunning(false) failed in onDestroy") }
            }
        }
        startedSuccessfully = false
        foregroundConfirmed = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** 进入前台时的默认通知；随后 refreshSummary 会替换成用户选中的样式。 */
    private fun buildNotification(): Notification = buildNotificationFor(this, NotificationPayload())

    /** 阶段 D：轻量纯文本通知（无 RemoteViews），用于 onStartCommand 快速 startForeground。 */
    private fun buildLightweightNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val contentIntent = PendingIntent.getActivity(
            this, 0, AppEntryRouter.openAutomationSettingsIntent(this), flags
        )
        val quickIntent = QuickCaptureLauncher.pendingIntent(
            this, QuickCaptureRequest(entry = QuickEntry.FG_NOTIFICATION),
            Constants.FOREGROUND_SERVICE_ID + 1
        )
        return NotificationCompat.Builder(this, Constants.CHANNEL_AUTO_CAPTURE)
            .setSmallIcon(R.drawable.ic_quick_add)
            .setContentTitle(getString(R.string.auto_capture_notification_title))
            .setContentText(getString(R.string.auto_capture_notification_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentIntent)
            .addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_quick_add, getString(R.string.quick_add), quickIntent
                ).build()
            )
            .build()
    }

    /** 兜底最小通知：连字符串资源 / 自定义布局都失败时仍要满足 startForeground 的通知要求。 */
    private fun buildMinimalNotification(): Notification =
        NotificationCompat.Builder(this, Constants.CHANNEL_AUTO_CAPTURE)
            .setSmallIcon(R.drawable.ic_quick_add)
            .setContentTitle("少花点儿")
            .setContentText("自动记账运行中")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    private fun createChannel() = ensureAutoCaptureChannel(this)

    private fun refreshSummary() {
        // v1.4.8：聚合查询与 RemoteViews 重建都下沉 IO，避免占用主线程。
        scope.launch(Dispatchers.IO) {
            runCatching { refreshSummaryNow() }
                .onFailure { Timber.w(it, "refresh fgs notification failed") }
        }
    }

    /** v1.4.8：可挂起的摘要刷新，供 IO 协程直接复用（不再二次 launch 回主线程）。 */
    private suspend fun refreshSummaryNow() {
        runCatching {
            val payload = collectPayload(applicationContext)
            NotifyGuard.safeNotify(
                this@AutoCaptureForegroundService,
                Constants.FOREGROUND_SERVICE_ID,
                buildNotificationFor(this@AutoCaptureForegroundService, payload)
            )
        }.onFailure { Timber.w(it, "refresh fgs notification failed") }
    }

    companion object {
        const val ACTION_START = "com.azu.bookkeeper.action.AUTO_CAPTURE_START"
        const val ACTION_STOP = "com.azu.bookkeeper.action.AUTO_CAPTURE_STOP"

        /** v1.4.5：通知栏「识屏记账」，复用已在运行的前台服务执行一次主动识屏。 */
        const val ACTION_CAPTURE_NOW = "com.azu.bookkeeper.action.AUTO_CAPTURE_CAPTURE_NOW"

        /** 识屏前把服务以 mediaProjection 类型拉起（Android 14+ createVirtualDisplay 的前置条件）。 */
        const val ACTION_START_PROJECTION = "com.azu.bookkeeper.action.AUTO_CAPTURE_START_PROJECTION"

        private const val AUTO_DISABLED_NOTIFICATION_ID = 1004
        private const val PREFS = "auto_capture_fgs"
        private const val KEY_PENDING_USER_STOP = "pending_user_stop"
        /** 无障碍守护检查周期：15 秒（关闭提示要及时）。 */
        private const val MAINTENANCE_INTERVAL_MS = 15_000L
        /** v1.4.8：通知摘要从每 4 轮 / 60 秒放宽到每 20 轮 / 5 分钟；账单变动有 refreshNow() 兜底。 */
        private const val SUMMARY_REFRESH_EVERY_N_TICKS = 20
        private const val STATE_WRITE_TIMEOUT_MS = 500L
        /** v1.5.2：夜间被清后台后的兜底自检周期；ELAPSED_REALTIME 不唤醒设备，不增加待机耗电。 */
        private const val KEEP_ALIVE_INTERVAL_MS = 15 * 60_000L
        private const val KEEP_ALIVE_REQUEST_CODE = 2105

        fun scheduleKeepAlive(context: Context) {
            runCatching {
                val app = context.applicationContext
                val manager = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                manager.setInexactRepeating(
                    AlarmManager.ELAPSED_REALTIME,
                    SystemClock.elapsedRealtime() + KEEP_ALIVE_INTERVAL_MS,
                    KEEP_ALIVE_INTERVAL_MS,
                    keepAlivePendingIntent(app)
                )
            }.onFailure { Timber.w(it, "schedule keep alive failed") }
        }

        fun cancelKeepAlive(context: Context) {
            runCatching {
                val app = context.applicationContext
                val manager = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                manager.cancel(keepAlivePendingIntent(app))
            }.onFailure { Timber.w(it, "cancel keep alive failed") }
        }

        private fun keepAlivePendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                KEEP_ALIVE_REQUEST_CODE,
                Intent(context, CaptureKeepAliveReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /** 启动请求结果：accepted 只表示系统接受请求，不代表服务已进入前台。 */
        data class StartAttempt(
            val accepted: Boolean,
            val errorClassName: String? = null,
            val errorMessage: String? = null
        )

        /**
         * 拉起服务；不向调用方抛异常，避免后台启动受限时把设置页 / Worker / 开机广播打崩。
         * 需要区分失败原因（后台限制 / 通知 / 其他）时用 [startDetailed]。
         */
        fun start(context: Context): Boolean = startDetailed(context).accepted

        fun startDetailed(context: Context): StartAttempt = try {
            val intent = Intent(context, AutoCaptureForegroundService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            StartAttempt(true)
        } catch (t: Throwable) {
            StartAttempt(false, t.javaClass.name, t.message)
        }

        /**
         * 停止服务：先落「用户主动停止」标记再 stopService。
         * 这样即使系统只回调 onDestroy 不回调 onStartCommand(ACTION_STOP)，也能执行完整清理。
         */
        fun stop(context: Context) {
            runCatching {
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_PENDING_USER_STOP, true).apply()
            }
            val intent = Intent(context, AutoCaptureForegroundService::class.java).setAction(ACTION_STOP)
            context.stopService(intent)
        }

        /** 读取并清除「用户主动停止」标记（onDestroy 使用）。 */
        fun consumeUserStopRequested(context: Context): Boolean = runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val flag = prefs.getBoolean(KEY_PENDING_USER_STOP, false)
            if (flag) prefs.edit().putBoolean(KEY_PENDING_USER_STOP, false).apply()
            flag
        }.getOrDefault(false)

        /**
         * 以 mediaProjection 类型拉起（或升级）前台服务；失败不抛异常。
         * Android 14+ 若没有该类型的前台服务，createVirtualDisplay 会直接 SecurityException。
         */
        fun startForProjection(context: Context): Boolean = try {
            val intent = Intent(context, AutoCaptureForegroundService::class.java)
                .setAction(ACTION_START_PROJECTION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            true
        } catch (_: Exception) {
            false
        }

        /** 通知是否真正可见（Android 13+ 等价于 POST_NOTIFICATIONS 是否授予）。 */
        fun areNotificationsEnabled(context: Context): Boolean = try {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        } catch (_: Exception) {
            false
        }

        /**
         * 账单变动或通知设置变更后，原地刷新常驻通知。
         *
         * 刻意不使用 startForegroundService：服务若启动失败会累加失败计数、最终把自动化开关关掉，
         * 而「刷新一下文案」绝不该有这种副作用。只在通知已经可见时替换它，不可见就什么都不做。
         */
        suspend fun refreshNow(context: Context) {
            val app = context.applicationContext
            runCatching {
                if (!areNotificationsEnabled(app)) return
                val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    ?: return
                if (manager.activeNotifications.none { it.id == Constants.FOREGROUND_SERVICE_ID }) return
                val payload = collectPayload(app)
                NotifyGuard.safeNotify(app, Constants.FOREGROUND_SERVICE_ID, buildNotificationFor(app, payload))
            }.onFailure { Timber.w(it, "refresh fgs notification failed") }
        }

        /** 惰性取依赖 + runCatching：数据库异常只让通知退回默认内容，不会崩进程。 */
        private suspend fun collectPayload(context: Context): NotificationPayload = runCatching {
            val ep = EntryPointAccessors.fromApplication(
                context.applicationContext, SummaryEntryPoint::class.java
            )
            val prefs = ep.displaySettings().settings.first()
            val bookId = ep.settings().defaultBookId.first().takeIf { it > 0L } ?: 0L
            val now = System.currentTimeMillis()
            val dayStart = DateTimeUtils.startOfDay(now)
            val dayEnd = DateTimeUtils.endOfDay(now)
            val monthStart = DateTimeUtils.startOfMonth(now)
            val monthEnd = DateTimeUtils.endOfMonth(now)

            val monthFen = if (bookId > 0L) {
                ep.billDao().sumExpenseBetween(bookId, monthStart, monthEnd)
            } else 0L
            val todayFen = if (bookId > 0L) {
                ep.billDao().sumExpenseBetween(bookId, dayStart, dayEnd)
            } else 0L
            val budgetLeft = if (bookId > 0L && prefs.showBudget) {
                val limit = ep.budgetRepository()
                    .effectiveTotalLimit(bookId, DateTimeUtils.monthKey(now))
                max(0L, limit - monthFen)
            } else 0L
            val lastBill = if (bookId > 0L && prefs.showLastBill) {
                ep.billDao().lastExpenseBetween(bookId, monthStart, monthEnd)
                    ?.let { "${it.remark.ifBlank { "未备注" }} ${Money.format(it.amountFen)}" }
                    .orEmpty()
            } else ""
            val count = if (bookId > 0L && prefs.showCount) {
                ep.billDao().countExpenseBetween(bookId, dayStart, dayEnd)
            } else 0

            NotificationPayload(
                prefs = prefs,
                summary = NotificationSummary(todayFen, monthFen, budgetLeft, lastBill, count)
            )
        }.getOrDefault(NotificationPayload())

        /**
         * 用 RemoteViews 生成专用通知布局；同时保留纯文本兜底，
         * 以免个别 ROM 不渲染自定义布局时通知变成空白。
         */
        private fun buildNotificationFor(context: Context, payload: NotificationPayload): Notification {
            val prefs = payload.prefs
            val summary = payload.summary
            val views = RemoteViews(context.packageName, R.layout.notification_quick_content)

            fun line(id: Int, enabled: Boolean, text: String) {
                views.setViewVisibility(id, if (enabled && text.isNotBlank()) View.VISIBLE else View.GONE)
                if (enabled) views.setTextViewText(id, text)
            }

            val compact = prefs.style == NotificationDisplayStyles.COMPACT
            if (compact) {
                val parts = mutableListOf<String>()
                if (prefs.showToday) parts += "今日 ${Money.format(summary.todayFen)}"
                if (prefs.showMonth) parts += "本月 ${Money.format(summary.monthFen)}"
                line(
                    R.id.nf_today,
                    parts.isNotEmpty(),
                    parts.joinToString(" · ").ifBlank { context.getString(R.string.auto_capture_notification_text) }
                )
                line(R.id.nf_month, false, "")
                line(R.id.nf_budget, false, "")
                line(R.id.nf_last, false, "")
                line(R.id.nf_count, false, "")
            } else {
                line(R.id.nf_today, prefs.showToday, "今日支出 ${Money.format(summary.todayFen)}")
                line(R.id.nf_month, prefs.showMonth, "本月支出 ${Money.format(summary.monthFen)}")
                line(R.id.nf_budget, prefs.showBudget, "预算剩余 ${Money.format(summary.budgetLeftFen)}")
                line(R.id.nf_last, prefs.showLastBill, "最近一笔 ${summary.lastBill}")
                line(R.id.nf_count, prefs.showCount, "今日 ${summary.todayCount} 笔")
                if (prefs.style == NotificationDisplayStyles.BIG) {
                    views.setTextViewTextSize(
                        R.id.nf_today, TypedValue.COMPLEX_UNIT_SP, 20f
                    )
                }
            }

            val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                android.app.PendingIntent.FLAG_IMMUTABLE
            val contentIntent = android.app.PendingIntent.getActivity(
                context,
                0,
                AppEntryRouter.openAutomationSettingsIntent(context),
                flags
            )
            val quickIntent = QuickCaptureLauncher.pendingIntent(
                context,
                QuickCaptureRequest(entry = QuickEntry.FG_NOTIFICATION),
                Constants.FOREGROUND_SERVICE_ID + 1
            )
            val ballIntent = android.app.PendingIntent.getActivity(
                context,
                Constants.FOREGROUND_SERVICE_ID + 2,
                Intent(context, QuickBallToggleActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                flags
            )
            // v1.3.34：一键暂停识屏。安全开关始终可见，不受「通知显示内容」偏好影响
            val pauseIntent = android.app.PendingIntent.getActivity(
                context,
                Constants.FOREGROUND_SERVICE_ID + 3,
                Intent(context, com.azu.bookkeeper.ui.quick.ScreenRecognitionToggleActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                flags
            )
            // v1.4.5：一键主动识屏记账。必须走已在运行的前台服务，不能拉 Activity：
            // Activity 会立刻抢走 active window，通知栏还没收起时识屏读到的就是通知栏。
            val captureNowIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                android.app.PendingIntent.getForegroundService(
                    context,
                    Constants.FOREGROUND_SERVICE_ID + 4,
                    Intent(context, AutoCaptureForegroundService::class.java)
                        .setAction(ACTION_CAPTURE_NOW),
                    flags
                )
            } else {
                android.app.PendingIntent.getService(
                    context,
                    Constants.FOREGROUND_SERVICE_ID + 4,
                    Intent(context, AutoCaptureForegroundService::class.java)
                        .setAction(ACTION_CAPTURE_NOW),
                    flags
                )
            }
            views.setOnClickPendingIntent(R.id.nf_root, contentIntent)
            views.setViewVisibility(
                R.id.nf_quick_add,
                if (prefs.showQuickAdd) View.VISIBLE else View.GONE
            )
            views.setOnClickPendingIntent(R.id.nf_quick_add, quickIntent)
            views.setViewVisibility(R.id.nf_capture_now, View.VISIBLE)
            views.setOnClickPendingIntent(R.id.nf_capture_now, captureNowIntent)
            views.setViewVisibility(
                R.id.nf_ball_toggle,
                if (prefs.showBallToggle) View.VISIBLE else View.GONE
            )
            views.setOnClickPendingIntent(R.id.nf_ball_toggle, ballIntent)
            // 暂停时显示「恢复识屏」，提醒用户当前处于闭眼状态
            views.setTextViewText(
                R.id.nf_pause_toggle,
                if (com.azu.bookkeeper.core.AutomationPause.isPaused(context)) "恢复识屏" else "暂停识屏"
            )
            views.setViewVisibility(R.id.nf_pause_toggle, View.VISIBLE)
            views.setOnClickPendingIntent(R.id.nf_pause_toggle, pauseIntent)
            views.setViewVisibility(R.id.nf_actions, View.VISIBLE)

            val fallback = buildPlainText(context, prefs, summary)
            return NotificationCompat.Builder(context, Constants.CHANNEL_AUTO_CAPTURE)
                .setSmallIcon(R.drawable.ic_quick_add)
                .setContentTitle(context.getString(R.string.auto_capture_notification_title))
                .setContentText(fallback)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(contentIntent)
                .setCustomContentView(views)
                .setCustomBigContentView(views)
                .addAction(
                    NotificationCompat.Action.Builder(
                        R.drawable.ic_quick_add,
                        context.getString(R.string.quick_add),
                        quickIntent
                    ).build()
                )
                .addAction(
                    NotificationCompat.Action.Builder(
                        R.drawable.ic_quick_add,
                        context.getString(R.string.recognition_capture),
                        captureNowIntent
                    ).build()
                )
                .build()
        }

        private fun buildPlainText(
            context: Context,
            prefs: NotificationDisplayPrefs,
            summary: NotificationSummary
        ): String {
            val parts = mutableListOf<String>()
            if (prefs.showToday) parts += "今日 ${Money.format(summary.todayFen)}"
            if (prefs.showMonth) parts += "本月 ${Money.format(summary.monthFen)}"
            if (prefs.showBudget) parts += "预算剩余 ${Money.format(summary.budgetLeftFen)}"
            if (prefs.showCount) parts += "${summary.todayCount} 笔"
            if (parts.isEmpty()) parts += context.getString(R.string.auto_capture_notification_text)
            return parts.joinToString(" · ") + " · 点「记一笔」随手记"
        }

        /**
         * 记录一次启动失败（阶段 E）：**不再把用户的自动化开关自动改成 false**。
         * 启动失败进入退避（ServiceRecoveryCoordinator），达到上限也只是停止自动重试，
         * 等用户重新打开 App / 手动恢复；用户期望状态保持不变。
         * @return 是否达到自动重试上限（仅为兼容旧签名，调用方不应据此关闭开关）。
         */
        suspend fun handleStartFailure(
            context: Context,
            settings: AutomationSettingsDataStore,
            nowMillis: Long = System.currentTimeMillis()
        ): Boolean {
            val app = context.applicationContext
            val kind = ServiceRecoveryCoordinator.lastFailureKind(app) ?: RecoveryFailureKind.UNKNOWN
            ServiceRecoveryCoordinator.onStartFailure(app, kind, "start failure", nowMillis)
            runCatching { settings.recordServiceStartFailure(nowMillis) }
            runCatching { settings.setServiceRunning(false) }
            val snap = ServiceRecoveryCoordinator.snapshot(app)
            if (snap.consecutiveFailures >= com.azu.bookkeeper.automation.runtime.RecoveryPolicy.MAX_ATTEMPTS) {
                showAutoDisabledNotice(app)
                return true
            }
            return false
        }

        /** 用现有自动化通知渠道告知用户「已降级」，不新增 strings 资源。 */
        private fun showAutoDisabledNotice(context: Context) {
            ensureAutoCaptureChannel(context)
            val notification = NotificationCompat.Builder(context, Constants.CHANNEL_AUTO_CAPTURE)
                .setSmallIcon(R.drawable.ic_quick_add)
                .setContentTitle("后台服务暂时不可用")
                .setContentText("自动记账服务多次启动失败，已暂停自动重试；你的自动化开关保持不变，打开 App 可重新恢复")
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .build()
            // 无通知权限时静默降级（统一走 NotifyGuard：先查权限再投递，部分 ROM 阻塞主线程而非抛
            // SecurityException，safeNotify 内部 runCatching 一并兜住）。自动化开关状态保持不变。
            NotifyGuard.safeNotify(context, AUTO_DISABLED_NOTIFICATION_ID, notification)
        }

        /**
         * 幂等恢复 / 刷新常驻通知，App 回到前台（MainActivity.onResume）时调用。
         *
         * v1.3.39：已经在跑且通知可见时直接返回，不再重复 startForegroundService。
         * 每次 start 都会走一遍 onStartCommand：重建 RemoteViews 通知 + 重查四组金额聚合，
         * 用户频繁切前后台时这些工作全落在主线程调度链路上，是「切回来一顿」的来源之一。
         * 仍然保留原来两种补救：进程被杀后 serviceRunning=true 但通知不在 → 重新拉起；
         * 通知权限被撤销 → 不启动、也不覆盖状态。
         */
        suspend fun ensureRunning(context: Context, settings: AutomationSettingsDataStore): Boolean {
            val appContext = context.applicationContext
            val enabled = settings.enabled.first()
            if (!enabled) {
                // 用户关闭自动化：标记 userStopped，之后任何恢复入口都不会自动拉起
                ServiceRecoveryCoordinator.onUserStopped(appContext)
                return false
            }
            val outcome = ServiceRecoveryCoordinator.reconcile(appContext, userEnabled = true)
            return outcome == com.azu.bookkeeper.automation.runtime.RecoveryOutcome.START_REQUESTED ||
                outcome == com.azu.bookkeeper.automation.runtime.RecoveryOutcome.ALREADY_RUNNING
        }

        /** 常驻通知是否还在通知栏里（Android 13+ 等价于「服务前台通知真的可见」）。 */
        fun isForegroundNotificationVisible(context: Context): Boolean = try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.activeNotifications?.any { it.id == Constants.FOREGROUND_SERVICE_ID } == true
        } catch (_: Exception) {
            false
        }
    }
}

/** 前台服务惰性依赖入口（避免字段注入在 onCreate 前崩服务）。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface CaptureServiceEntryPoint {
    fun automationSettings(): AutomationSettingsDataStore
    fun quickScreenCaptureRunner(): QuickScreenCaptureRunner
}

/** 常驻通知需要的惰性依赖入口（不在服务 onCreate 阶段做字段注入重依赖）。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface SummaryEntryPoint {
    fun billDao(): BillDao
    fun settings(): SettingsRepository
    fun displaySettings(): NotificationDisplaySettings
    fun budgetRepository(): BudgetRepository
}
