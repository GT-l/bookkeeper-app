package com.azu.bookkeeper.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity

@Dao
interface PageSignatureDao {

    @Query("SELECT * FROM page_signatures")
    suspend fun all(): List<PageSignatureEntity>

    @Query("SELECT * FROM page_signatures WHERE enabled = 1")
    suspend fun enabled(): List<PageSignatureEntity>

    @Query("SELECT * FROM page_signatures WHERE enabled = 1 AND verified = 1")
    suspend fun enabledVerified(): List<PageSignatureEntity>

    @Query("SELECT * FROM page_signatures WHERE package_name = :pkg AND enabled = 1")
    suspend fun enabledByPackage(pkg: String): List<PageSignatureEntity>

    @Query("SELECT * FROM page_signatures WHERE signature_id = :signatureId LIMIT 1")
    suspend fun findById(signatureId: String): PageSignatureEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(signature: PageSignatureEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(signatures: List<PageSignatureEntity>)

    @Query("DELETE FROM page_signatures")
    suspend fun deleteAll()
}
