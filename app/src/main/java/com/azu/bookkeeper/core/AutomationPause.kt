package com.azu.bookkeeper.core

import android.content.Context

/**
 * v1.3.34：一键暂停识屏（安全加固）。
 *
 * 为什么用 SharedPreferences 而不是 DataStore Flow：
 * 暂停判定发生在无障碍回调、短信广播、通知监听三条**不同组件**的同步路径上，
 * 有的甚至在主线程且只有 ~10s 窗口；DataStore 的异步 Flow 在这里要么要阻塞读、
 * 要么要另起协程，容易漏判。SharedPreferences 同步读、跨进程可见、写入即刻生效，
 * 正好满足「按一下通知栏按钮，所有链路立刻停手」的语义。
 *
 * 设计：
 * - 默认 false（运行中），与「自动化总开关 enabled」独立——暂停不清数据、不关通知；
 * - 暂停期间所有自动记账源（节点读屏 / 截图 OCR / 通知 / 短信 / 摇一摇）都不提交；
 * - 手动记账与一键补记不受影响（那两条路不经过本状态）。
 */
object AutomationPause {

    private const val PREFS = "automation_pause"
    private const val KEY_PAUSED = "paused"

    fun isPaused(context: Context): Boolean = runCatching {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_PAUSED, false)
    }.getOrDefault(false)

    fun setPaused(context: Context, value: Boolean) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_PAUSED, value).apply()
        }
    }
}
