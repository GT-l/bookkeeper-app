package com.azu.bookkeeper.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库迁移 v4 → v5（少花点儿 v1.4.3，首页「又记错了！」）。
 *
 * 只给 bills 增加一个 source_package 列并给旧数据填默认空串，
 * **不改动任何既有列、不重建表**，用户已有账单数据完全不受影响。
 *
 * 用途：识屏自动入账时把来源包名一起落库，用户之后在首页标记「又记错了」时，
 * 才能用「包名 + 归一化文本」算出与自动入账时一致的页面指纹，
 * 把纠错写进 v1.4.2 的 recognition_feedback 闭环，而不是另起一套记录。
 */
val MIGRATION_4_5 = object : Migration(4, 5) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE bills ADD COLUMN source_package TEXT NOT NULL DEFAULT ''"
        )
    }
}
