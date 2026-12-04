package com.azu.bookkeeper.automation.permission

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * v1.4.7：无障碍异常的**全局事件总线**（进程内单例）。
 *
 * 为什么需要：
 * 旧实现里唯一会弹可见 Dialog 的地方是「设置页 / 自检页」的 ViewModel，
 * 只有用户主动打开那两页才会检测；而用户是在别的 App 付款时才发现识屏没反应，
 * 根本不会来设置页。守护服务的轻卡片又用 OverlayVerifyView 实现，
 * 其 canShow() 依赖「无障碍服务还活着 || 悬浮窗权限」——服务被关掉时第一项必为 false，
 * 用户通常也没开悬浮窗权限，于是轻卡片必定 return false，什么都不会弹。
 *
 * 现在：检测方（MainActivity.onResume / 前台服务守护 / 服务 onDestroy）统一把异常
 * publish 到这里；MainActivity 在 Compose 根部订阅，用系统 AlertDialog 弹出，
 * 不依赖无障碍窗口、不需要悬浮窗权限，也不需要用户先进设置页。
 *
 * replay=1：MainActivity 可能在事件发布后才完成订阅（冷启动 / 进程重启），
 * 用 replay 保证「刚启动时就已经关着」也能弹一次。extraBufferCapacity 给无订阅者时兜底。
 */
object A11yAlertBus {

    private val _events = MutableSharedFlow<AccessibilityAnomaly>(
        replay = 1, extraBufferCapacity = 4
    )
    val events: SharedFlow<AccessibilityAnomaly> = _events.asSharedFlow()

    /** 发布异常；无订阅者时也接纳（replay 会在新订阅时补发）。 */
    fun publish(anomaly: AccessibilityAnomaly) {
        _events.tryEmit(anomaly)
    }
}
