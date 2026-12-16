package com.azu.bookkeeper.automation.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * v1.5.6：位置先验的 JVM 单测。位置只进进程内、不落库，所以直接测 object 行为。
 */
class AnnotationPositionTrackerTest {

    private val lines = listOf("支付成功", "-¥25.00", "瑞幸咖啡", "生椰拿铁", "2026-12-16 10:00")

    @Before
    fun reset() = AnnotationPositionTracker.clear()

    @Test
    fun `学习后按行取到角色`() {
        AnnotationPositionTracker.learn(
            "hashA", lines,
            mapOf(1 to AnnotationPositionTracker.ROLE_AMOUNT, 2 to AnnotationPositionTracker.ROLE_PURPOSE)
        )
        assertEquals(AnnotationPositionTracker.ROLE_AMOUNT, AnnotationPositionTracker.bestRole("hashA", 1))
        assertEquals(AnnotationPositionTracker.ROLE_PURPOSE, AnnotationPositionTracker.bestRole("hashA", 2))
        assertNull(AnnotationPositionTracker.bestRole("hashA", 4))
    }

    @Test
    fun `firstIndexOf 找到该角色最早的行`() {
        AnnotationPositionTracker.learn(
            "hashA", lines,
            mapOf(2 to AnnotationPositionTracker.ROLE_GOODS, 3 to AnnotationPositionTracker.ROLE_GOODS)
        )
        assertEquals(2, AnnotationPositionTracker.firstIndexOf("hashA", AnnotationPositionTracker.ROLE_GOODS))
        assertNull(AnnotationPositionTracker.firstIndexOf("hashA", AnnotationPositionTracker.ROLE_AMOUNT))
    }

    @Test
    fun `同页不同角色多行互不覆盖`() {
        AnnotationPositionTracker.learn(
            "hashA", lines,
            mapOf(
                0 to AnnotationPositionTracker.ROLE_REMARK,
                1 to AnnotationPositionTracker.ROLE_AMOUNT,
                3 to AnnotationPositionTracker.ROLE_GOODS
            )
        )
        val hints = AnnotationPositionTracker.hints("hashA")!!
        assertEquals(3, hints.byIndex.size)
        assertEquals(AnnotationPositionTracker.ROLE_REMARK, hints.byIndex[0]?.keys?.first())
    }

    @Test
    fun `越界行号与非法角色被忽略`() {
        AnnotationPositionTracker.learn(
            "hashA", lines,
            mapOf(99 to AnnotationPositionTracker.ROLE_AMOUNT, 1 to "BOGUS")
        )
        assertNull(AnnotationPositionTracker.hints("hashA")?.byIndex?.get(99))
        assertNull(AnnotationPositionTracker.bestRole("hashA", 1))
    }

    @Test
    fun `重复学习累加计数`() {
        AnnotationPositionTracker.learn("hashA", lines, mapOf(1 to AnnotationPositionTracker.ROLE_AMOUNT))
        AnnotationPositionTracker.learn("hashA", lines, mapOf(1 to AnnotationPositionTracker.ROLE_AMOUNT))
        val counts = AnnotationPositionTracker.hints("hashA")!!.byIndex[1]!!
        assertEquals(2, counts[AnnotationPositionTracker.ROLE_AMOUNT])
    }
}
