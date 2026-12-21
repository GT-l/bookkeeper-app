package com.azu.bookkeeper.automation.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 阶段 B：运行时维度汇总纯函数单测。 */
class RuntimeStateReducerTest {

    private fun dims(
        userEnabled: Boolean = true,
        permissionGranted: Boolean = true,
        bound: Boolean = true,
        initialized: Boolean = true,
        initFailed: Boolean = false,
        backoff: Boolean = false,
        paused: Boolean = false,
        fgsRunning: Boolean = true,
        ocrAvailable: Boolean = true,
        pageReadable: Boolean = true
    ) = RuntimeDimensions(
        userEnabled = userEnabled,
        permissionGranted = permissionGranted,
        bound = bound,
        initialized = initialized,
        initFailed = initFailed,
        backoff = backoff,
        paused = paused,
        fgsRunning = fgsRunning,
        ocrAvailable = ocrAvailable,
        pageReadable = pageReadable
    )

    @Test
    fun `用户关闭自动化优先显示已关闭`() {
        assertEquals(RuntimeDisplayState.DISABLED, RuntimeStateReducer.derive(dims(userEnabled = false)))
        assertFalse(RuntimeStateReducer.isFullyReady(dims(userEnabled = false)))
    }

    @Test
    fun `未授权显示等待授权`() {
        assertEquals(
            RuntimeDisplayState.PERMISSION_REQUIRED,
            RuntimeStateReducer.derive(dims(permissionGranted = false, bound = false, initialized = false))
        )
    }

    @Test
    fun `已绑定但未初始化只能是正在连接而不是运行正常`() {
        val d = dims(bound = true, initialized = false)
        assertEquals(RuntimeDisplayState.INITIALIZING, RuntimeStateReducer.derive(d))
        assertFalse(RuntimeStateReducer.isFullyReady(d))
    }

    @Test
    fun `初始化失败已绑定显示 ERROR 未绑定显示 DEGRADED`() {
        assertEquals(
            RuntimeDisplayState.ERROR,
            RuntimeStateReducer.derive(dims(bound = true, initialized = false, initFailed = true))
        )
        assertEquals(
            RuntimeDisplayState.DEGRADED,
            RuntimeStateReducer.derive(dims(bound = false, initialized = false, initFailed = true))
        )
    }

    @Test
    fun `未绑定且退避显示暂时不可用`() {
        assertEquals(
            RuntimeDisplayState.BACKOFF,
            RuntimeStateReducer.derive(dims(bound = false, initialized = false, backoff = true))
        )
        assertEquals(
            RuntimeDisplayState.WAITING_FOR_BIND,
            RuntimeStateReducer.derive(dims(bound = false, initialized = false, backoff = false))
        )
    }

    @Test
    fun `暂停优先于就绪`() {
        assertEquals(RuntimeDisplayState.PAUSED, RuntimeStateReducer.derive(dims(paused = true)))
        assertFalse(RuntimeStateReducer.isFullyReady(dims(paused = true)))
    }

    @Test
    fun `OCR 不可用或页面不可读降级为服务暂时不可用`() {
        assertEquals(RuntimeDisplayState.DEGRADED, RuntimeStateReducer.derive(dims(ocrAvailable = false)))
        assertEquals(RuntimeDisplayState.DEGRADED, RuntimeStateReducer.derive(dims(pageReadable = false)))
    }

    @Test
    fun `全部维度正常才是 READY`() {
        val d = dims()
        assertEquals(RuntimeDisplayState.READY, RuntimeStateReducer.derive(d))
        assertTrue(RuntimeStateReducer.isFullyReady(d))
        assertEquals("", RuntimeStateReducer.advice(d))
    }

    @Test
    fun `非就绪状态都给出非空操作建议`() {
        val states = listOf(
            dims(userEnabled = false),
            dims(permissionGranted = false),
            dims(bound = false, initialized = false),
            dims(bound = true, initialized = false),
            dims(paused = true),
            dims(ocrAvailable = false),
            dims(bound = true, initialized = false, initFailed = true)
        )
        states.forEach { assertTrue(RuntimeStateReducer.advice(it).isNotBlank()) }
    }
}
