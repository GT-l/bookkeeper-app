package com.azu.bookkeeper

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.azu.bookkeeper.BuildConfig
import com.azu.bookkeeper.automation.classify.SeedRuleInitializer
import com.azu.bookkeeper.automation.learning.PageTextAnnotationUseCase
import com.azu.bookkeeper.automation.service.ServiceRestartWorker
import com.azu.bookkeeper.core.FirstRunSeeder
import com.azu.bookkeeper.core.LegacyCleanup
import com.azu.bookkeeper.worker.NotificationWorker
import com.azu.bookkeeper.worker.RecurringBillWorker
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * 应用入口。
 *
 * 集成 Hilt 依赖图，并把 Hilt 的 [HiltWorkerFactory] 交给 WorkManager，
 * 供 T3 的周期账单 Worker / T5 的服务探活 Worker 使用。
 */
@HiltAndroidApp
class BookkeeperApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var seedRuleInitializer: SeedRuleInitializer

    @Inject
    lateinit var firstRunSeeder: FirstRunSeeder

    @Inject
    lateinit var legacyCleanup: LegacyCleanup

    @Inject
    lateinit var annotationUseCase: PageTextAnnotationUseCase

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setMinimumLoggingLevel(android.util.Log.INFO)
            .build()

    override fun onCreate() {
        super.onCreate()
        // 崩溃自愈必须最先执行：检测「上次启动即崩」的循环（如强杀导致 SQLCipher 库损坏），
        // 备份并重建数据库，保证用户永远能打开 App。内部已自兜底，不允许抛出。
        runCatching { com.azu.bookkeeper.core.CrashGuard.install(this) }
        // 全局崩溃栈落盘：任何 Java 崩溃都会写文件，下次进「识屏自检」页可直接复制
        runCatching { com.azu.bookkeeper.core.CrashLog.install(this) }
        // 崩溃探针：始终开启，记录「崩溃前最后执行到哪一步」（native 崩溃/被系统杀进程时唯一线索）
        runCatching { com.azu.bookkeeper.core.BootTrace.init(this) }
        // 阶段 A/B：统一故障时间线 + 进程启动标记 + 运行时总控初始维度。
        // 必须在 ProcessLivenessGuard.onColdStart 之前初始化：onColdStart 会把「上次进程退出原因」
        // 写入这条时间线，时间线没初始化就只能丢事件。
        runCatching {
            com.azu.bookkeeper.automation.runtime.FaultTimeline.init(this)
            com.azu.bookkeeper.automation.runtime.FaultTimeline.record(
                this,
                com.azu.bookkeeper.automation.runtime.TimelineEvent.PROCESS_START,
                "pid=${android.os.Process.myPid()} v=${BuildConfig.VERSION_NAME} sdk=${android.os.Build.VERSION.SDK_INT}"
            )
            // 权限维度先用精确组件名匹配填一次真实值（不凭「曾经开启」的本地记录）
            val granted = com.azu.bookkeeper.automation.permission.PermissionGuide(this)
                .isAccessibilityEnabled()
            com.azu.bookkeeper.automation.runtime.AutomationRuntimeController.setPermissionGranted(granted)
        }
        // 识屏日志：读取上次开关状态（用户开启识屏后开始记录）
        runCatching { com.azu.bookkeeper.core.CaptureLog.init(this) }
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        // 悬浮层服务运行在独立进程 :overlay，只为「崩了不拖死主进程」；该进程不需要
        // WorkManager / 种子数据 / 识别规则，更要避免两个进程同时打开 SQLCipher 库。
        // Hilt 组件已在 super.onCreate() 里建好，这里提前返回不影响 EntryPointAccessors。
        if (!com.azu.bookkeeper.core.CrashGuard.isMainProcess(this)) return
        // 无障碍守护已并入自动记账前台服务（每 15 秒检查），不再单独占一条常驻通知。
        // v1.5.4：冷启动检测「自动化开着但心跳已超时」= 夜间被系统静默杀死，
        // 标记待复查，MainActivity 启动时会当场复查无障碍并给出明确提示。
        runCatching { com.azu.bookkeeper.core.ProcessLivenessGuard.onColdStart(this) }
        // 截屏通道对账：上次调用没收尾（进程被杀）→ 自动熔断该通道，避免反复闪退
        runCatching { com.azu.bookkeeper.core.CaptureBreakerStore.reconcile(this) }
        // v1.3.34：更新完成后静默删除下载的 APK（覆盖安装已生效，90MB 安装包不再有用）。
        // 放在主进程启动、与 legacyCleanup 的一次性门控解耦：每次启动都清，失败只记日志。
        runCatching { com.azu.bookkeeper.core.update.UpdateInstaller.cleanupDownloadedApks(this) }
            .onFailure { Timber.w(it, "update apk cleanup failed") }
        val workManager = WorkManager.getInstance(this)
        workManager.enqueueUniquePeriodicWork(
            "recurring_bills",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RecurringBillWorker>(1, TimeUnit.DAYS).build()
        )
        workManager.enqueueUniquePeriodicWork(
            "daily_reminder",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<NotificationWorker>(1, TimeUnit.DAYS).build()
        )
        // T5：自动化服务探活（Doze 下延迟，非实时）
        workManager.enqueueUniquePeriodicWork(
            ServiceRestartWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ServiceRestartWorker>(
                ServiceRestartWorker.INTERVAL_MINUTES, TimeUnit.MINUTES
            ).build()
        )
        // 首启种子数据（默认账本 + 默认分类 + 默认账户）与 T6 种子规则串行执行：
        // 种子规则依赖 defaultBookId 指向的账本，必须先落账本再注入规则。
        // 失败只记日志不崩溃：用户仍可手动在账本管理页建账本。
        appScope.launch {
            runCatching { legacyCleanup.runIfNeeded() }
                .onFailure { Timber.w(it, "legacy cleanup failed") }
            runCatching { firstRunSeeder.ensureSeeded() }
                .onFailure { Timber.w(it, "first run seed failed") }
            runCatching { seedRuleInitializer.initialize() }
                .onFailure { Timber.w(it, "seed rules init failed") }
            // v1.5.7：从已落库标注重建运行时的「位置先验 + 用途反向词库」。
            // 这两层是进程内内存（不写库、不上传），不重建就会「重启即清、算法不进步」。
            // 放在种子数据之后，避免和首启建库抢 DAO；单页失败整体静默，不影响启动。
            runCatching { annotationUseCase.rebuildRuntimeCache() }
                .onFailure { Timber.w(it, "rebuild annotation cache failed") }
        }
    }
}
