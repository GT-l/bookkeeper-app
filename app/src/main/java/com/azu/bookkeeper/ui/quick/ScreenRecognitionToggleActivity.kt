package com.azu.bookkeeper.ui.quick

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import com.azu.bookkeeper.automation.service.AutoCaptureForegroundService
import com.azu.bookkeeper.core.AutomationPause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * v1.3.34：通知栏「暂停 / 恢复识屏」按钮的落地页。
 *
 * 沿用 QuickBallToggleActivity 的思路：用透明 Activity 而不是 BroadcastReceiver，
 * 从通知点击进入属于用户交互，可以合法刷新通知；切换状态后立刻 finish。
 * 暂停状态写在 SharedPreferences，无障碍 / 短信 / 通知三条链路同步读取，即刻停手。
 */
class ScreenRecognitionToggleActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val wasPaused = AutomationPause.isPaused(applicationContext)
        val next = !wasPaused
        AutomationPause.setPaused(applicationContext, next)
        Toast.makeText(
            applicationContext,
            if (next) "识屏已暂停（手动记账不受影响）" else "识屏已恢复",
            Toast.LENGTH_SHORT
        ).show()
        // 让通知上的按钮文案立刻切换为「恢复识屏」/「暂停识屏」
        scope.launch { runCatching { AutoCaptureForegroundService.refreshNow(applicationContext) } }
        finish()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
