package com.azu.bookkeeper.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.azu.bookkeeper.data.local.db.entity.PageTextAnnotationEntity

@Dao
interface PageTextAnnotationDao {

    @Query("SELECT * FROM page_text_annotations WHERE page_hash = :hash LIMIT 1")
    suspend fun findByHash(hash: String): PageTextAnnotationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PageTextAnnotationEntity)

    /** 导出配置文件用：只取有用户标注（至少标了金额 / 方向 / 用途分类）的页面，避免空样本污染训练集。 */
    @Query(
        "SELECT * FROM page_text_annotations " +
            "WHERE amount_line != '' OR direction != '' OR purpose_tag_id > 0 " +
            "ORDER BY updated_at DESC"
    )
    suspend fun annotatedPages(): List<PageTextAnnotationEntity>

    @Query("SELECT COUNT(*) FROM page_text_annotations")
    suspend fun count(): Int

    @Query("DELETE FROM page_text_annotations")
    suspend fun clearAll()

    @Query("SELECT * FROM page_text_annotations")
    suspend fun getAll(): List<PageTextAnnotationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<PageTextAnnotationEntity>)

    @Query("DELETE FROM page_text_annotations")
    suspend fun deleteAll()
}
