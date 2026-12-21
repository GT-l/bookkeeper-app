package com.azu.bookkeeper.automation.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 阶段 A：进程退出原因分类纯函数单测（不依赖 Android 框架）。 */
class ProcessExitClassifierTest {

    @Test
    fun `Java 崩溃归类为 JAVA_CRASH`() {
        assertEquals(
            ExitCategory.JAVA_CRASH,
            ProcessExitClassifier.classify(ProcessExitClassifier.REASON_CRASH, 0, "java.lang.RuntimeException", 100)
        )
    }

    @Test
    fun `崩溃描述为 ANR 时归类为 ANR`() {
        assertEquals(
            ExitCategory.ANR,
            ProcessExitClassifier.classify(ProcessExitClassifier.REASON_CRASH, 0, "ANR in com.azu.bookkeeper", 100)
        )
    }

    @Test
    fun `Native 崩溃归类为 NATIVE_CRASH`() {
        assertEquals(
            ExitCategory.NATIVE_CRASH,
            ProcessExitClassifier.classify(ProcessExitClassifier.REASON_CRASH_NATIVE, 11, "SIGSEGV", 100)
        )
    }

    @Test
    fun `低内存回收归类为 LOW_MEMORY`() {
        assertEquals(
            ExitCategory.LOW_MEMORY,
            ProcessExitClassifier.classify(ProcessExitClassifier.REASON_LOW_MEMORY, 0, "", 400)
        )
    }

    @Test
    fun `用户主动停止归类为 USER_STOPPED`() {
        assertEquals(
            ExitCategory.USER_STOPPED,
            ProcessExitClassifier.classify(ProcessExitClassifier.REASON_USER_STOPPED, 0, "", 0)
        )
        assertEquals(
            ExitCategory.USER_STOPPED,
            ProcessExitClassifier.classify(ProcessExitClassifier.REASON_USER_REQUESTED, 0, "", 0)
        )
    }

    @Test
    fun `权限变化与应用更新分别归类`() {
        assertEquals(
            ExitCategory.PERMISSION_CHANGE,
            ProcessExitClassifier.classify(ProcessExitClassifier.REASON_PERMISSION_CHANGE, 0, "", 0)
        )
        assertEquals(
            ExitCategory.APP_UPDATE,
            ProcessExitClassifier.classify(ProcessExitClassifier.REASON_PACKAGE_UPDATED, 0, "", 0)
        )
    }

    @Test
    fun `系统信号终止归类为 SYSTEM_SIGNAL 而不是崩溃`() {
        assertEquals(
            ExitCategory.SYSTEM_SIGNAL,
            ProcessExitClassifier.classify(ProcessExitClassifier.REASON_SIGNALED, 9, "SIGKILL", 0)
        )
    }

    @Test
    fun `初始化失败归类为 INIT_FAILURE`() {
        assertEquals(
            ExitCategory.INIT_FAILURE,
            ProcessExitClassifier.classify(ProcessExitClassifier.REASON_INITIALIZATION_FAILURE, 0, "", 0)
        )
    }

    @Test
    fun `未知 reason 归类为 UNKNOWN 不伪造原因`() {
        assertEquals(
            ExitCategory.UNKNOWN,
            ProcessExitClassifier.classify(999, 0, "", 0)
        )
    }

    @Test
    fun `crashLike 只覆盖崩溃 ANR 与初始化失败`() {
        assertTrue(ProcessExitClassifier.isCrashLike(ExitCategory.JAVA_CRASH))
        assertTrue(ProcessExitClassifier.isCrashLike(ExitCategory.NATIVE_CRASH))
        assertTrue(ProcessExitClassifier.isCrashLike(ExitCategory.ANR))
        assertTrue(ProcessExitClassifier.isCrashLike(ExitCategory.INIT_FAILURE))
        assertFalse(ProcessExitClassifier.isCrashLike(ExitCategory.LOW_MEMORY))
        assertFalse(ProcessExitClassifier.isCrashLike(ExitCategory.USER_STOPPED))
        assertFalse(ProcessExitClassifier.isCrashLike(ExitCategory.UNKNOWN))
    }

    @Test
    fun `去重键相同输入一致且不同退出时间不同`() {
        val a = ProcessExitClassifier.dedupKey("com.azu.bookkeeper", 1234, 1_700_000_000_000L, 4)
        val b = ProcessExitClassifier.dedupKey("com.azu.bookkeeper", 1234, 1_700_000_000_000L, 4)
        val c = ProcessExitClassifier.dedupKey("com.azu.bookkeeper", 1234, 1_700_000_001_000L, 4)
        assertEquals(a, b)
        assertNotEquals(a, c)
    }

    @Test
    fun `没有系统退出记录时只陈述心跳事实不宣称被杀`() {
        val text = ProcessExitClassifier.describeWithoutSystemRecord(heartbeatStale = true, processAgeMs = 5_000L)
        assertTrue(text.contains("心跳"))
        assertTrue(text.contains("不能"))
        assertFalse(text.contains("被系统杀死"))
        assertFalse(text.startsWith("上次被系统"))
    }
}
