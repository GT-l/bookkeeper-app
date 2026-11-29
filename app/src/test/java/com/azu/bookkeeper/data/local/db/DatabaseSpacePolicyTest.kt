package com.azu.bookkeeper.data.local.db

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.3.27 数据库空间回收策略单测。
 *
 * 覆盖「该不该重写整库」的三个边界：空闲量太小、空闲占比太低、频繁调用。
 * 真实设备上 VACUUM 是整库重写，误判一次就是几百毫秒的卡顿，所以阈值必须有测试兜住。
 */
class DatabaseSpacePolicyTest {

    private fun stats(freePages: Long, pageCount: Long, pageSize: Long = 4096L) =
        DbSpaceStats(pageCount = pageCount, freePages = freePages, pageSize = pageSize)

    @Test
    fun `空闲页不足 512KB 不回收`() {
        // 100 页 × 4096B ≈ 400KB < 512KB 阈值
        assertFalse(DbSpacePolicy.shouldReclaim(stats(freePages = 100L, pageCount = 200L)))
    }

    @Test
    fun `空闲占比过半且超过阈值时回收`() {
        // 空库 1MB，其中 600KB 是删行腾出来的空闲页：重写能省一半以上
        val s = stats(freePages = 150L, pageCount = 250L)
        assertTrue(s.freeBytes >= DbSpacePolicy.MIN_FREE_BYTES)
        assertTrue(DbSpacePolicy.shouldReclaim(s))
    }

    @Test
    fun `库很大但空闲占比低时不回收`() {
        // 10MB 库只空了 600KB（6%）：重写整库代价远大于收益
        val s = stats(freePages = 150L, pageCount = 2500L)
        assertFalse(DbSpacePolicy.shouldReclaim(s))
    }

    @Test
    fun `没有空闲页时不回收`() {
        assertFalse(DbSpacePolicy.shouldReclaim(stats(freePages = 0L, pageCount = 250L)))
    }

    @Test
    fun `页大小为 0 的异常快照不回收`() {
        // 读 PRAGMA 失败会给出全 0 快照，不能因此触发整库重写
        assertFalse(DbSpacePolicy.shouldReclaim(DbSpaceStats()))
    }

    @Test
    fun `首次运行允许尝试`() {
        assertTrue(DbSpacePolicy.shouldAttempt(nowMillis = 1_000L, lastAttemptAtMillis = 0L))
    }

    @Test
    fun `一天内不重复尝试`() {
        val last = 1_000_000L
        assertFalse(DbSpacePolicy.shouldAttempt(last + 60_000L, last))
        assertTrue(DbSpacePolicy.shouldAttempt(last + DbSpacePolicy.ATTEMPT_INTERVAL_MS, last))
    }

    @Test
    fun `原文体积按两表合计`() {
        val s = DbSpaceStats(eventTextBytes = 1024L, billTextBytes = 2048L)
        assertTrue(s.textBytes == 3072L)
    }
}
