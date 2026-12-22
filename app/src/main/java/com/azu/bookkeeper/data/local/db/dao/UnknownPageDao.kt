package com.azu.bookkeeper.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.azu.bookkeeper.data.local.db.entity.UnknownPageEntity

@Dao
interface UnknownPageDao {

    @Query("SELECT * FROM unknown_pages WHERE review_status = 'pending' ORDER BY event_time DESC")
    suspend fun pending(): List<UnknownPageEntity>

    @Query("SELECT * FROM unknown_pages ORDER BY event_time DESC LIMIT :limit OFFSET :offset")
    suspend fun paged(limit: Int, offset: Int): List<UnknownPageEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(unknown: UnknownPageEntity): Long

    @Query("SELECT COUNT(*) FROM unknown_pages WHERE page_hash = :hash")
    suspend fun countByHash(hash: String): Int

    @Query("UPDATE unknown_pages SET review_status = :status, reviewed_at = :now, rejection_reason = :reason WHERE row_id = :rowId")
    suspend fun updateReview(rowId: Long, status: String, reason: String, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM unknown_pages WHERE review_status = :status")
    suspend fun deleteByStatus(status: String): Int

    @Query("SELECT * FROM unknown_pages")
    suspend fun getAll(): List<UnknownPageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<UnknownPageEntity>): List<Long>

    @Query("DELETE FROM unknown_pages")
    suspend fun deleteAll()
}
