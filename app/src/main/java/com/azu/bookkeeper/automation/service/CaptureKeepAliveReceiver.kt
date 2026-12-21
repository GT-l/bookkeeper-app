package com.azu.bookkeeper.automation.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.azu.bookkeeper.data.local.datastore.AutomationSettingsDataStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * v1.5.2：夜间被系统清后台后的低频自检兜底。
 *
 * 只做一件事：自动化开关还开着、常驻通知却不在了 → 重新拉起前台服务。
 * 用 AlarmManager 的 **ELAPSED_REALTIME（不唤醒设备）**，15 分钟一次，
 * 夜间 Doze 期间不会额外唤醒手机，用户解锁后自然会补一次；
 * 因此它不会抵消 v1.4.7 的待机耗电优化。
 *
 * 与 START_STICKY / BOOT_COMPLETED 互补：
 * - START_STICKY：进程被杀后系统立刻重建，但在部分 ROM 上会被省电策略压制；
 * - BOOT_COMPLETED：只覆盖开机；
 * - 本接收器：覆盖「开机后长时间运行 + 夜间被杀」这段空窗。
 *
 * 用户 force-stop 后静态广播仍不触发，这是 Android 系统限制，设置页已如实说明。
 */
class CaptureKeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val pending = goAsync()
        scope.launch(ioDispatcher) {
            try {
                val app = context.applicationContext
                val entry = runCatching {
                    EntryPointAccessors.fromApplication(app, KeepAliveEntryPoint::class.java)
                }.getOrNull() ?: return@launch
                val settings = runCatching { entry.automationSettings() }.getOrNull() ?: return@launch
                if (!settings.enabled.first()) return@launch
                // 阶段 E：统一恢复入口（去重 / 退避 / 与当前进程会话对账）
                com.azu.bookkeeper.automation.runtime.ServiceRecoveryCoordinator.requestStart(
                    app,
                    com.azu.bookkeeper.automation.runtime.RecoveryTrigger.ALARM,
                    userEnabled = true
                )
            } catch (t: Throwable) {
                Timber.w(t, "keep alive check failed (ignored)")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob())
        /** 用固定调度器而不是 Dispatchers.IO：接收器进程级作用域，避免随宿主生命周期取消。 */
        private val ioDispatcher: CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO
    }
}

/** 惰性依赖：广播里不用 @AndroidEntryPoint 字段注入，避免启动期依赖异常把进程打崩。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface KeepAliveEntryPoint {
    fun automationSettings(): AutomationSettingsDataStore
}
