package com.azu.bookkeeper.automation.permission

import com.azu.bookkeeper.automation.runtime.RuntimeStateReducer
import com.azu.bookkeeper.automation.runtime.AutomationRuntimeController
import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.azu.bookkeeper.automation.service.PaymentAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** 权限状态与设置页跳转（主架构 §5.5）：每个权限缺失都有明确引导，不静默失败。 */
@Singleton
class PermissionGuide @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun isAccessibilityEnabled(): Boolean {
        // ACCESSIBILITY_ENABLED 是全局汇总值，重绑期间可能短暂为 0。
        // 以本组件的精确登记为准，遇到 ROM 限制读取时才回退到真实绑定。
        return runCatching {
            val services = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return@runCatching isAccessibilityServiceBound()
            AccessibilityComponentMatcher.isOurServiceEnabled(
                services, context.packageName, PaymentAccessibilityService::class.java.name
            )
        }.getOrElse { isAccessibilityServiceBound() }
    }

    /**
     * 阶段 B：系统是否真正授予了无障碍权限且服务已就绪（READY）。
     * `current() != null` 只代表实例引用存在（BOUND），不代表初始化完成、识屏可用。
     */
    fun isAccessibilityServiceReady(): Boolean = runCatching {
        isAccessibilityServiceBound() &&
            RuntimeStateReducer.readerReady(AutomationRuntimeController.snapshot())
    }.getOrDefault(false)

    /** 进程启动和运行期间的临时解绑都给系统一次重绑窗口。 */
    fun bindingAgeMs(): Long {
        val sinceDisconnect = System.currentTimeMillis() - accessibilityLastDisconnectedAt()
        return minOf(processAgeMs(), sinceDisconnect.takeIf { it >= 0L } ?: Long.MAX_VALUE)
    }

    /** 首次授权但从未成功连接（进程启动宽限期过后仍成立）。 */
    fun isAuthorizedButNeverConnected(): Boolean =
        isAccessibilityEnabled() && !accessibilityServiceEverConnected() &&
            processAgeMs() >= REBIND_GRACE_MS

    /**
     * 服务是否真的连上过（心跳）。部分 ROM 会把系统开关显示成开、但服务已被杀掉，
     * 或反过来在用户返回后自动关掉服务。设置页用这个给用户更准确的提示。
     */
    fun accessibilityServiceEverConnected(): Boolean = accessibilityLastConnectedAt() > 0L

    /**
     * 服务此刻是否真的绑定在本进程（v1.4.3）。
     *
     * 无障碍服务与 App 同进程，[PaymentAccessibilityService.current] 就是绑定的实时事实；
     * 用它判定「开关亮但服务已解绑」比 lastDisconnected > lastConnected 的时间戳更可靠，
     * 避免锁屏 / 息屏后服务尚未重连的瞬间被误判成解绑而反复弹窗。
     */
    fun isAccessibilityServiceBound(): Boolean = runCatching {
        PaymentAccessibilityService.current() != null
    }.getOrDefault(false)

    /**
     * v1.6.0：当前进程已运行多久（毫秒）。
     *
     * 进程被系统杀掉后重建时，系统绑定无障碍服务是异步的：刚启动的前十几秒
     * `current()` 为空是正常现象，不能立刻判成「服务失效」。超过 [REBIND_GRACE_MS]
     * 仍未绑定，才说明开关虽然开着、服务其实已经不可用了。
     */
    fun processAgeMs(): Long = runCatching {
        android.os.SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis()
    }.getOrDefault(Long.MAX_VALUE)

    /**
     * v1.6.0：**开关开着但服务没在运行**（用户反馈「无障碍按钮是打开的，但功能不可用」）。
     *
     * 旧判据只看系统开关，进程被杀后开关仍亮着 → 永远判健康、永远不提示。
     * 现在看进程内实时绑定状态：曾经连上过 + 开关还开着 + 现在没绑定 + 已过启动宽限期。
     */
    fun isAccessibilityEnabledButDead(): Boolean {
        if (!isAccessibilityEnabled()) return false
        if (isAccessibilityServiceBound()) return false
        if (!accessibilityServiceEverConnected()) return false
        if (bindingAgeMs() < REBIND_GRACE_MS) return false
        return true
    }

    /** v1.6.0：最后一次服务心跳（30s 一次），诊断用。 */
    fun accessibilityLastHeartbeatAt(): Long = runCatching {
        a11yPrefs().getLong(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.KEY_LAST_HEARTBEAT,
            0L
        )
    }.getOrDefault(0L)


    /** 最后一次「服务连上」的时间戳（0 表示从未连上）。 */
    fun accessibilityLastConnectedAt(): Long = runCatching {
        context.getSharedPreferences(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.PREFS,
            Context.MODE_PRIVATE
        ).getLong(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.KEY_LAST_CONNECTED,
            0L
        )
    }.getOrDefault(0L)

    /** 最后一次「服务被解绑/销毁」的时间戳（判断是否连上后又被 ROM 干掉）。 */
    fun accessibilityLastDisconnectedAt(): Long = runCatching {
        context.getSharedPreferences(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.PREFS,
            Context.MODE_PRIVATE
        ).getLong(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.KEY_LAST_DISCONNECTED,
            0L
        )
    }.getOrDefault(0L)

    /** 上次连接时无障碍截屏能力是否已注册（canTakeScreenshot）。 */
    fun accessibilityCanTakeScreenshot(): Boolean = runCatching {
        context.getSharedPreferences(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.PREFS,
            Context.MODE_PRIVATE
        ).getBoolean(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.KEY_CAN_SHOT,
            false
        )
    }.getOrDefault(false)

    /** 本次「连上 → 被撤销」的存活毫秒数；0 表示没有记录。 */
    fun accessibilityLastLifespanMs(): Long = runCatching {
        a11yPrefs().getLong(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.KEY_LAST_LIFESPAN,
            0L
        )
    }.getOrDefault(0L)

    /** 服务累计连上次数（进程重启后仍累加，用来看是不是「反复秒关」）。 */
    fun accessibilityConnectCount(): Int = runCatching {
        a11yPrefs().getInt(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.KEY_CONNECT_COUNT,
            0
        )
    }.getOrDefault(0)

    /** 上次连上时的进程 pid：连接 / 断开 pid 相同说明是解绑，不同说明进程被重建过。 */
    fun accessibilityConnectPid(): Int = runCatching {
        a11yPrefs().getInt(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.KEY_CONNECT_PID,
            0
        )
    }.getOrDefault(0)

    /** 上次连上时该进程已运行的毫秒数。 */
    fun accessibilityProcessAgeAtConnectMs(): Long = runCatching {
        a11yPrefs().getLong(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.KEY_PROCESS_AGE,
            0L
        )
    }.getOrDefault(0L)

    /**
     * 多次连接期间 pid 是否始终相同。true 表示进程从未被杀，
     * 于是「后台保活 / 自启动 / 电池白名单」这条排查线可以直接排除。
     */
    fun accessibilityPidStable(): Boolean = runCatching {
        val p = a11yPrefs()
        p.getInt(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.KEY_CONNECT_COUNT, 0
        ) >= 2 && !p.getBoolean(
            com.azu.bookkeeper.automation.service.PaymentAccessibilityService.KEY_PID_CHANGED, false
        )
    }.getOrDefault(false)

    /**
     * 安装来源。GitHub 下载的 APK 属于侧载，Android 13+ 的「受限设置」会把
     * 无障碍开关置灰或开了又自动关掉；把来源写进诊断报告能一眼确认这一点。
     */
    fun installSourceText(): String = runCatching {
        val pm = context.packageManager
        val source = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val info = pm.getInstallSourceInfo(context.packageName)
            listOfNotNull(info.installingPackageName, info.initiatingPackageName)
                .distinct().joinToString(", ")
        } else {
            @Suppress("DEPRECATION")
            pm.getInstallerPackageName(context.packageName).orEmpty()
        }
        source.ifBlank { "未知 / 侧载或 ADB 安装（非应用商店）" }
    }.getOrDefault("读取失败")

    private fun a11yPrefs() = context.getSharedPreferences(
        com.azu.bookkeeper.automation.service.PaymentAccessibilityService.PREFS,
        Context.MODE_PRIVATE
    )

    fun isNotificationListenerEnabled(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            val listener = android.content.ComponentName(context,
                com.azu.bookkeeper.automation.service.PaymentNotificationListenerService::class.java)
            runCatching {
                context.getSystemService(android.app.NotificationManager::class.java)
                    ?.isNotificationListenerAccessGranted(listener)
            }.getOrNull()?.let { return it }
        }
        return runCatching {
            androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        }.getOrDefault(false)
    }


    fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * 短信只处理系统新到广播，无须读取历史短信。接收器限制发送方持有 BROADCAST_SMS。
     */
    fun hasSmsPermission(): Boolean = SMS_RUNTIME_PERMISSIONS.all { permission ->
        ContextCompat.checkSelfPermission(context, permission) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    // 注意：这些 Intent 不再带 FLAG_ACTIVITY_NEW_TASK。
    // 之前带这个 flag 从 Activity 启动系统设置会新建 task，用户授权完按返回时
    // 常常直接回到桌面，表现为「每开一个权限 App 就退出一次」。
    // 由 Activity context（ActivityResultLauncher）启动即可留在原 task，返回原页面。

    fun accessibilitySettingsIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    fun notificationListenerSettingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    fun overlaySettingsIntent(): Intent =
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )

    /** 短信权限撤销：跳应用详情页，文案说明「关闭后其他识别方式继续工作」。 */
    fun appDetailsIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    companion object {
        /** v1.6.0：进程启动后给系统重新绑定无障碍服务的宽限期。 */
        private const val REBIND_GRACE_MS = 15_000L

        /** 设置页 ActivityResultContracts.RequestMultiplePermissions 使用，与 hasSmsPermission 同源。 */
        val SMS_RUNTIME_PERMISSIONS: Array<String> = arrayOf(
            Manifest.permission.RECEIVE_SMS
        )
    }
}
