package com.azu.bookkeeper.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.azu.bookkeeper.data.local.db.entity.ManualCapturePageEntity

@Dao
interface ManualCapturePageDao {

    @Query("SELECT * FROM manual_capture_pages WHERE page_hash = :hash LIMIT 1")
    suspend fun findByHash(hash: String): ManualCapturePageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ManualCapturePageEntity)

    @Query("SELECT * FROM manual_capture_pages WHERE learned = 1")
    suspend fun learnedPages(): List<ManualCapturePageEntity>

    @Query("SELECT COUNT(*) FROM manual_capture_pages WHERE learned = 1")
    suspend fun learnedCount(): Int

    @Query(
        "UPDATE manual_capture_pages SET auto_trigger_count = auto_trigger_count + 1, " +
            "last_auto_at = :atMs WHERE page_hash = :hash"
    )
    suspend fun markAutoTriggered(hash: String, atMs: Long)

    /** 有界清理：长期既没手动识屏、也没自动触发过的页面统计自动删除（隐私 + 体积控制）。 */
    @Query(
        "DELETE FROM manual_capture_pages " +
            "WHERE last_seen_at < :beforeMs AND last_auto_at < :beforeMs"
    )
    suspend fun deleteStaleBefore(beforeMs: Long): Int

    @Query("SELECT * FROM manual_capture_pages")
    suspend fun getAll(): List<ManualCapturePageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ManualCapturePageEntity>)

    @Query("DELETE FROM manual_capture_pages")
    suspend fun deleteAll()
}
