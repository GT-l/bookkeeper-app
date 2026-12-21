package com.azu.bookkeeper.automation.permission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 阶段 F：13 类无障碍情境分类 + 精确组件名匹配单测。 */
class AccessibilityStateClassifierTest {

    private val pkg = "com.azu.bookkeeper"
    private val svc = "com.azu.bookkeeper.automation.service.PaymentAccessibilityService"

    @Test
    fun `从未授权与授权被关闭可区分`() {
        assertEquals(
            AccessibilitySituation.NEVER_AUTHORIZED,
            AccessibilityStateClassifier.classify(
                AccessibilityFacts(permissionGranted = false, everConnected = false)
            )
        )
        assertEquals(
            AccessibilitySituation.PERMISSION_OFF,
            AccessibilityStateClassifier.classify(
                AccessibilityFacts(permissionGranted = false, everConnected = true)
            )
        )
    }

    @Test
    fun `已绑定未初始化与初始化失败分别归类`() {
        assertEquals(
            AccessibilitySituation.BINDING,
            AccessibilityStateClassifier.classify(
                AccessibilityFacts(permissionGranted = true, bound = true, initialized = false)
            )
        )
        assertEquals(
            AccessibilitySituation.CONNECTED_INIT_FAILED,
            AccessibilityStateClassifier.classify(
                AccessibilityFacts(
                    permissionGranted = true, bound = true, initialized = false, initFailed = true
                )
            )
        )
    }

    @Test
    fun `未绑定在宽限期内是正在绑定超过宽限期是授权开但未连接`() {
        assertEquals(
            AccessibilitySituation.BINDING,
            AccessibilityStateClassifier.classify(
                AccessibilityFacts(
                    permissionGranted = true, bound = false, processAgeMs = 3_000L
                )
            )
        )
        assertEquals(
            AccessibilitySituation.ENABLED_NOT_CONNECTED,
            AccessibilityStateClassifier.classify(
                AccessibilityFacts(
                    permissionGranted = true, bound = false, processAgeMs = 60_000L
                )
            )
        )
    }

    @Test
    fun `暂停优先于就绪`() {
        assertEquals(
            AccessibilitySituation.PAUSED,
            AccessibilityStateClassifier.classify(
                AccessibilityFacts(
                    permissionGranted = true, bound = true, initialized = true, paused = true
                )
            )
        )
    }

    @Test
    fun `服务正常时区分无节点 无事件 截图不可用 OCR失败 规则未命中 前台服务停止 就绪`() {
        val base = AccessibilityFacts(
            permissionGranted = true,
            bound = true,
            initialized = true,
            fgsRunning = true,
            eventCountToday = 5
        )
        assertEquals(AccessibilitySituation.READY, AccessibilityStateClassifier.classify(base))
        assertEquals(
            AccessibilitySituation.NO_NODES,
            AccessibilityStateClassifier.classify(base.copy(pageReadable = false))
        )
        assertEquals(
            AccessibilitySituation.NO_EVENTS,
            AccessibilityStateClassifier.classify(base.copy(eventCountToday = 0))
        )
        assertEquals(
            AccessibilitySituation.SCREENSHOT_UNAVAILABLE,
            AccessibilityStateClassifier.classify(
                base.copy(lastCaptureFailed = true, screenshotAvailable = false)
            )
        )
        assertEquals(
            AccessibilitySituation.OCR_FAILED,
            AccessibilityStateClassifier.classify(
                base.copy(lastCaptureFailed = true, lastCaptureReasonName = "OCR_EMPTY")
            )
        )
        assertEquals(
            AccessibilitySituation.RULE_NOT_MATCHED,
            AccessibilityStateClassifier.classify(
                base.copy(lastCaptureFailed = true, lastCaptureReasonName = "EXTRACT_EMPTY")
            )
        )
        assertEquals(
            AccessibilitySituation.FGS_STOPPED,
            AccessibilityStateClassifier.classify(base.copy(fgsRunning = false))
        )
    }

    @Test
    fun `只有需要用户处理的情境才打扰`() {
        assertFalse(AccessibilityStateClassifier.needsUserAttention(AccessibilitySituation.READY))
        assertFalse(AccessibilityStateClassifier.needsUserAttention(AccessibilitySituation.BINDING))
        assertFalse(AccessibilityStateClassifier.needsUserAttention(AccessibilitySituation.PAUSED))
        assertTrue(AccessibilityStateClassifier.needsUserAttention(AccessibilitySituation.PERMISSION_OFF))
        assertTrue(
            AccessibilityStateClassifier.needsUserAttention(
                AccessibilitySituation.CONNECTED_INIT_FAILED
            )
        )
    }

    @Test
    fun `组件名精确匹配不会把同前缀或别的应用当成自己`() {
        val enabled = "$pkg/$svc:com.other.app/com.other.app.Service"
        assertTrue(AccessibilityComponentMatcher.isOurServiceEnabled(enabled, pkg, svc))
        // 同前缀包名不算
        assertFalse(
            AccessibilityComponentMatcher.isOurServiceEnabled(
                "com.azu.bookkeeper.pro/com.azu.bookkeeper.pro.Svc", pkg, svc
            )
        )
        // 同一应用的其他服务不算
        assertFalse(
            AccessibilityComponentMatcher.isOurServiceEnabled(
                "$pkg/com.azu.bookkeeper.automation.service.OtherService", pkg, svc
            )
        )
        // 短类名 .Service 可展开
        assertTrue(
            AccessibilityComponentMatcher.matches(
                "$pkg/.automation.service.PaymentAccessibilityService", pkg, svc
            )
        )
        assertFalse(AccessibilityComponentMatcher.isOurServiceEnabled("", pkg, svc))
    }

    @Test
    fun `ROM 提示按厂商给出但不直接认定故障原因`() {
        assertTrue(AccessibilityStateClassifier.romHint("vivo").contains("i管家"))
        assertTrue(AccessibilityStateClassifier.romHint("Xiaomi").contains("自启动"))
        assertTrue(AccessibilityStateClassifier.romHint("HUAWEI").contains("启动管理"))
        assertTrue(AccessibilityStateClassifier.romHint("OPPO").isNotBlank())
        assertTrue(AccessibilityStateClassifier.romHint("samsung").isNotBlank())
        assertTrue(AccessibilityStateClassifier.romHint("Google").isNotBlank())
        assertTrue(AccessibilityStateClassifier.romHint("unknown-brand").isNotBlank())
    }
}
