package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.core.QuickGestureCodes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.3.31 P0-2：关闭手势后不得常驻指纹回调。 */
class FingerprintGesturePolicyTest {

    private val sdk = FingerprintGesturePolicy.androidMinSdk()

    @Test
    fun `选择指纹上滑且设备支持时注册`() {
        assertTrue(
            FingerprintGesturePolicy.shouldRegister(QuickGestureCodes.FINGER_UP, sdk, true)
        )
        assertFalse(
            FingerprintGesturePolicy.shouldUnregister(QuickGestureCodes.FINGER_UP, sdk, true)
        )
    }

    @Test
    fun `关闭手势时必须解绑`() {
        assertTrue(
            FingerprintGesturePolicy.shouldUnregister(QuickGestureCodes.OFF, sdk, true)
        )
    }

    @Test
    fun `切到摇一摇时必须解绑`() {
        assertTrue(
            FingerprintGesturePolicy.shouldUnregister(QuickGestureCodes.SHAKE, sdk, true)
        )
    }

    @Test
    fun `系统版本或控制器不支持时不注册`() {
        assertFalse(
            FingerprintGesturePolicy.shouldRegister(QuickGestureCodes.FINGER_DOWN, sdk - 1, true)
        )
        assertFalse(
            FingerprintGesturePolicy.shouldRegister(QuickGestureCodes.FINGER_DOWN, sdk, false)
        )
    }

    @Test
    fun `废弃的无障碍按钮选项不注册`() {
        assertFalse(
            FingerprintGesturePolicy.shouldRegister(
                QuickGestureCodes.DEPRECATED_ACCESSIBILITY_BUTTON, sdk, true
            )
        )
    }
}
