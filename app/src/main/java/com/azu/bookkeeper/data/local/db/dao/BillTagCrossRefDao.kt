package com.azu.bookkeeper.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.azu.bookkeeper.data.local.db.entity.BillTagCrossRef

/** 账单 ↔ 标签关联表（旧结构遗留，备份快照需要完整覆盖，避免恢复后残留脏关联）。 */
@Dao
interface BillTagCrossRefDao {

    @Query("SELECT * FROM bill_tag_cross_ref")
    suspend fun getAll(): List<BillTagCrossRef>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<BillTagCrossRef>)

    @Query("DELETE FROM bill_tag_cross_ref")
    suspend fun deleteAll()
}
