package com.azu.bookkeeper.data.local.db

import androidx.sqlite.db.SupportSQLiteDatabase
import com.azu.bookkeeper.core.CaptureBudget
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 数据库体积快照（只读，供存储排查页展示与回收决策使用）。
 *
 * 单位说明：页数 × 页大小 = 字节；`*TextBytes` 用 `CAST(col AS BLOB)` 取真实字节数
 * （SQLite 的 `LENGTH()` 对 TEXT 返回字符数，中文会被低估约 3 倍）。
 */
data class DbSpaceStats(
    val pageCount: Long = 0L,
    val freePages: Long = 0L,
    val pageSize: Long = 0L,
    val eventRows: Long = 0L,
    val billRows: Long = 0L,
    val eventTextBytes: Long = 0L,
    val billTextBytes: Long = 0L
) {
    val totalBytes: Long get() = pageCount * pageSize

    /** 已删除但文件没还给系统的空间（freelist）。VACUUM 之后这个值才归零。 */
    val freeBytes: Long get() = freePages * pageSize

    val freeRatio: Float get() = if (totalBytes <= 0L) 0f else freeBytes.toFloat() / totalBytes

    /** OCR 原文在库里占的字节（事件表 + 账单表）。 */
    val textBytes: Long get() = eventTextBytes + billTextBytes
}

/**
 * v1.3.27：SQLite 空间回收策略（纯函数，可 JVM 单测）。
 *
 * 背景：v1.3.22 已经把 `capture_events.raw_text` 截断到 2000 字，并加了 7 天终态清理，
 * 但**删行不会让文件变小**——SQLite 只是把腾出来的页挂进 freelist 复用，`.db` 文件仍是历史
 * 峰值体积。用户看到的就是「几十条记录还是 4MB」。
 *
 * 回收（VACUUM）要把整库重写一遍，代价与库体积成正比，所以不能每次都做：
 * - 只有空闲空间够大（≥512KB 且占比 ≥20%）才值得；
 * - 一天最多尝试一次，避免频繁全库重写；
 * - 有前台重活（下载更新）时直接跳过，CPU 优先给用户正在等的事。
 */
object DbSpacePolicy {

    /** 低于这个空闲量不值得重写整库（几百 KB 的浮动很常见）。 */
    const val MIN_FREE_BYTES = 512L * 1024L

    /** 空闲页占比低于此值说明碎片不严重，收益不明显。 */
    const val MIN_FREE_RATIO = 0.20f

    /** 两次回收尝试的最小间隔。 */
    const val ATTEMPT_INTERVAL_MS = 24L * 60L * 60L * 1000L

    fun shouldAttempt(nowMillis: Long, lastAttemptAtMillis: Long): Boolean =
        lastAttemptAtMillis <= 0L || nowMillis - lastAttemptAtMillis >= ATTEMPT_INTERVAL_MS

    fun shouldReclaim(stats: DbSpaceStats): Boolean {
        if (stats.totalBytes <= 0L || stats.freePages <= 0L) return false
        if (stats.freeBytes < MIN_FREE_BYTES) return false
        return stats.freeRatio >= MIN_FREE_RATIO
    }
}

/**
 * 数据库体积检查与空间回收。
 *
 * 只做两件事：读 PRAGMA/行数给出体积构成；在空闲页够多时执行 VACUUM 把文件真正缩小。
 * 不删任何业务数据——删行仍然只走 `CaptureDao.deleteTerminalOlderThan`（只动终态事件）。
 */
@Singleton
class DatabaseSpaceReclaimer @Inject constructor(
    private val database: BookkeeperDatabase
) {

    private var lastAttemptAt = 0L

    /** 只读快照；任何异常都返回 null，不让统计失败影响调用方。 */
    fun stats(): DbSpaceStats? = runCatching {
        read(database.openHelper.readableDatabase)
    }.getOrNull()

    /**
     * 空闲页够多时重写整库回收空间。返回是否真的执行了 VACUUM。
     *
     * @param force 用户在「存储排查」里手动点「立即整理」时为 true，跳过节流与收益阈值，
     *              但仍然遵守「有前台重活时不动」这条闸门。
     */
    suspend fun reclaim(force: Boolean = false, nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (CaptureBudget.isBusy) {
            Timber.d("数据库整理跳过：正在下载更新，先让出 CPU")
            return false
        }
        if (!force && !DbSpacePolicy.shouldAttempt(nowMillis, lastAttemptAt)) return false
        val before = stats() ?: return false
        if (!force && !DbSpacePolicy.shouldReclaim(before)) {
            lastAttemptAt = nowMillis
            return false
        }
        // 任务表里也允许存在「行已删、空间没还」的情况；先截断 WAL 再 VACUUM，
        // 否则 -wal 文件会继续按旧峰值占据磁盘。
        runCatching {
            database.openHelper.writableDatabase.execSQL("PRAGMA wal_checkpoint(TRUNCATE)")
        }.onFailure { Timber.w(it, "wal_checkpoint 失败，继续尝试 VACUUM") }

        val ok = runCatching {
            // VACUUM 不能在事务里执行；这里不在任何 Room 事务上下文中，直接走底层连接。
            database.openHelper.writableDatabase.execSQL("VACUUM")
        }.onFailure { Timber.w(it, "数据库整理（VACUUM）失败") }.isSuccess

        lastAttemptAt = nowMillis
        if (ok) {
            val after = stats()
            Timber.i(
                "数据库整理完成：空闲 %.1fKB → %.1fKB，事件 %d 行，账单 %d 行",
                before.freeBytes / 1024.0,
                (after?.freeBytes ?: 0L) / 1024.0,
                after?.eventRows ?: 0L,
                after?.billRows ?: 0L
            )
        }
        return ok
    }

    private fun read(db: SupportSQLiteDatabase): DbSpaceStats {
        var pageCount = 0L
        var freePages = 0L
        var pageSize = 0L
        db.query("PRAGMA page_count").use { c -> if (c.moveToFirst()) pageCount = c.getLong(0) }
        db.query("PRAGMA freelist_count").use { c -> if (c.moveToFirst()) freePages = c.getLong(0) }
        db.query("PRAGMA page_size").use { c -> if (c.moveToFirst()) pageSize = c.getLong(0) }

        var eventRows = 0L
        var billRows = 0L
        var eventTextBytes = 0L
        var billTextBytes = 0L
        db.query("SELECT COUNT(*), IFNULL(SUM(LENGTH(CAST(raw_text AS BLOB))), 0) FROM capture_events")
            .use { c ->
                if (c.moveToFirst()) {
                    eventRows = c.getLong(0)
                    eventTextBytes = c.getLong(1)
                }
            }
        db.query("SELECT COUNT(*), IFNULL(SUM(LENGTH(CAST(ocr_raw_text AS BLOB))), 0) FROM bills")
            .use { c ->
                if (c.moveToFirst()) {
                    billRows = c.getLong(0)
                    billTextBytes = c.getLong(1)
                }
            }
        return DbSpaceStats(
            pageCount = pageCount,
            freePages = freePages,
            pageSize = pageSize,
            eventRows = eventRows,
            billRows = billRows,
            eventTextBytes = eventTextBytes,
            billTextBytes = billTextBytes
        )
    }
}
