package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.core.QuickGestureCodes

/**
 * v1.3.31：指纹手势回调的条件注册策略（P0-2，纯函数可单测）。
 *
 * 旧实现几乎无条件 `registerFingerprintGestureCallback`，哪怕用户在设置里选了
 * 「不启用」或「摇一摇」，回调仍常驻，真机上会干扰前台操作。
 *
 * 注册必须同时满足：用户选的是四向指纹之一、系统版本支持、控制器可用。
 * 任一条件不满足就 unregister（由服务调用方执行），关闭状态下不得常驻回调。
 */
object FingerprintGesturePolicy {

    fun shouldRegister(
        selectedCode: Int,
        sdkInt: Int,
        controllerAvailable: Boolean,
        minSdk: Int = androidMinSdk()
    ): Boolean = controllerAvailable &&
        sdkInt >= minSdk &&
        QuickGestureCodes.isFingerprint(selectedCode)

    /** 与 [shouldRegister] 相反的判定，供服务在设置变更时直接决定是否解绑。 */
    fun shouldUnregister(
        selectedCode: Int,
        sdkInt: Int,
        controllerAvailable: Boolean,
        minSdk: Int = androidMinSdk()
    ): Boolean = !shouldRegister(selectedCode, sdkInt, controllerAvailable, minSdk)

    /**
     * 测试与生产共用的最低版本。放在函数里而不是常量引用 Build，
     * 是为了让 JVM 单测不依赖 android.jar 的 Build 桩。
     */
    fun androidMinSdk(): Int = 26 // Build.VERSION_CODES.O
}
