package com.azu.bookkeeper.ui.settings

/**
 * A3：全局「记一笔」入口总览的纯函数清单。
 *
 * 只根据传入的真实状态生成展示项，不持有状态、不写死开关：
 * - 有独立开关的入口（悬浮球 / 系统手势 / 通知栏动作）显示其真实开关值；
 * - 依赖系统权限的入口（快捷方式 / 小组件）显示权限或添加状态说明；
 * - 首页 FAB 恒可用，明确标注「不可单独关闭」。
 *
 * 参数与 [AutomationSettingsViewModel.UiState] 的真实字段一一对应，纯 JVM 可测。
 */
object QuickEntryOverview {

    data class Input(
        val enabled: Boolean,
        val floatingBallEnabled: Boolean,
        val overlayGranted: Boolean,
        val gestureEnabled: Boolean,
        val gestureLabel: String,
        val notificationQuickAddVisible: Boolean,
        val notificationGranted: Boolean,
        val recognitionPaused: Boolean
    )

    data class Entry(
        val id: String,
        val name: String,
        val statusText: String,
        val enabled: Boolean,
        val settingsRoute: String?,
        /** 没有独立开关的入口，如实说明不可单独关闭。 */
        val note: String = ""
    )

    fun build(input: Input): List<Entry> = listOf(
        Entry(
            id = "fab",
            name = "首页「记一笔」按钮",
            statusText = "常驻可用",
            enabled = true,
            settingsRoute = null,
            note = "无独立开关，随 App 启动即可用"
        ),
        Entry(
            id = "shortcut",
            name = "桌面快捷方式",
            statusText = "已添加则由系统桌面管理",
            enabled = true,
            settingsRoute = null,
            note = "无独立开关，在桌面长按图标管理"
        ),
        Entry(
            id = "widget",
            name = "桌面小组件",
            statusText = "已添加则由系统桌面管理",
            enabled = true,
            settingsRoute = null,
            note = "无独立开关，在桌面添加 / 移除"
        ),
        Entry(
            id = "notification",
            name = "常驻通知「记一笔」",
            statusText = if (!input.notificationGranted) "通知权限未授予"
            else if (!input.enabled) "自动记账总开关关闭"
            else if (!input.notificationQuickAddVisible) "已在通知栏隐藏"
            else "已显示",
            enabled = input.enabled && input.notificationGranted && input.notificationQuickAddVisible,
            settingsRoute = "notification_settings"
        ),
        Entry(
            id = "floating_ball",
            name = "悬浮球单击",
            statusText = if (input.floatingBallEnabled && input.overlayGranted) "已开启"
            else if (input.floatingBallEnabled) "悬浮窗权限未授予"
            else "已关闭",
            enabled = input.floatingBallEnabled && input.overlayGranted,
            settingsRoute = "automation_settings"
        ),
        Entry(
            id = "gesture",
            name = "系统手势（${input.gestureLabel}）",
            statusText = if (input.gestureEnabled) "已开启" else "已关闭",
            enabled = input.gestureEnabled,
            settingsRoute = "quick_gesture_settings"
        ),
        Entry(
            id = "recognition_pause",
            name = "识屏暂停 / 恢复",
            statusText = if (input.recognitionPaused) "已暂停（所有自动源停手）" else "运行中",
            enabled = !input.recognitionPaused,
            settingsRoute = "automation_settings"
        )
    )
}
