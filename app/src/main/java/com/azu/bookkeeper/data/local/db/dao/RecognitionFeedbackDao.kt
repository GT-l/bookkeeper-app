package com.azu.bookkeeper.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.azu.bookkeeper.data.local.db.entity.RecognitionFeedbackEntity

@Dao
interface RecognitionFeedbackDao {
    @Insert suspend fun insert(feedback: RecognitionFeedbackEntity): Long

    @Query("SELECT COUNT(*) FROM recognition_feedback WHERE page_hash = :hash")
    suspend fun countByHash(hash: String): Int

    @Query("SELECT * FROM recognition_feedback WHERE page_hash = :hash ORDER BY event_time ASC")
    suspend fun listByHash(hash: String): List<RecognitionFeedbackEntity>

    @Query("SELECT * FROM recognition_feedback ORDER BY event_time DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<RecognitionFeedbackEntity>

    @Query("DELETE FROM recognition_feedback WHERE event_time < :before")
    suspend fun deleteBefore(before: Long): Int

    @Query("DELETE FROM recognition_feedback WHERE page_hash = :hash")
    suspend fun deleteByHash(hash: String): Int

    @Query("SELECT * FROM recognition_feedback")
    suspend fun getAll(): List<RecognitionFeedbackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<RecognitionFeedbackEntity>): List<Long>

    @Query("DELETE FROM recognition_feedback")
    suspend fun deleteAll()
}
