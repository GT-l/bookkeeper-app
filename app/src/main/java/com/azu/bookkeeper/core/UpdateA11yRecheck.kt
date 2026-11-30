package com.azu.bookkeeper.core

import android.content.Context

/**
 * v1.3.34：更新完成后复查无障碍授权。
 *
 * 背景：部分 ROM 在覆盖安装 / 系统升级后会重置第三方无障碍服务的授权，
 * 用户看到的是「更新完自动记账就不动了，设置页开关还在但服务没连上」。
 * 与其静默失败，不如在更新后主动查一次：没开就弹窗引导去系统设置重新授权。
 *
 * 用一次性标记而不是每次启动都弹：标记由 BootReceiver 在
 * ACTION_MY_PACKAGE_REPLACED（覆盖安装完成）时写入， MainActivity 消费一次即清。
 * 这样普通启动不会打扰，只有真正更新过才复查。
 */
object UpdateA11yRecheck {

    private const val PREFS = "update_a11y_recheck"
    private const val KEY_PENDING = "pending"

    fun markPending(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_PENDING, true).apply()
        }
    }

    /** 读取并清除标记：保证弹窗只出现一次，用户关掉后不再打扰。 */
    fun consumePending(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = runCatching { prefs.getBoolean(KEY_PENDING, false) }.getOrDefault(false)
        if (pending) runCatching { prefs.edit().putBoolean(KEY_PENDING, false).apply() }
        return pending
    }
}
