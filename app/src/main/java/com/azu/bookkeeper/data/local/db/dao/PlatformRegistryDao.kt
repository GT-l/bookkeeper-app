package com.azu.bookkeeper.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.azu.bookkeeper.data.local.db.entity.PlatformEntity

@Dao
interface PlatformRegistryDao {

    @Query("SELECT * FROM platform_registry")
    suspend fun all(): List<PlatformEntity>

    @Query("SELECT * FROM platform_registry WHERE enabled = 1")
    suspend fun enabled(): List<PlatformEntity>

    @Query("SELECT * FROM platform_registry WHERE platform_id = :platformId LIMIT 1")
    suspend fun findById(platformId: String): PlatformEntity?

    @Query("SELECT * FROM platform_registry WHERE package_names_json LIKE '%' || :pkg || '%' LIMIT 1")
    suspend fun findByPackage(pkg: String): PlatformEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(platform: PlatformEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(platforms: List<PlatformEntity>)

    @Query("DELETE FROM platform_registry")
    suspend fun deleteAll()
}
