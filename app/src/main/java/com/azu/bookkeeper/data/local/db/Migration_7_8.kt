package com.azu.bookkeeper.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库迁移 v7 → v8（v1.5.3：标注页用途标签）。
 *
 * 只给 page_text_annotations 加两列，不重建表、不改原始数据。
 * 老标注的用途标签为空，识别行为与 v1.5.2 完全一致。
 */
val MIGRATION_7_8 = object : Migration(7, 8) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE page_text_annotations " +
                "ADD COLUMN purpose_tag_id INTEGER NOT NULL DEFAULT 0"
        )
        db.execSQL(
            "ALTER TABLE page_text_annotations " +
                "ADD COLUMN purpose_tag_name TEXT NOT NULL DEFAULT ''"
        )
    }
}
