package com.azu.bookkeeper.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库迁移 v5 → v6（少花点儿 v1.5.0：手动识屏页面学习）。
 *
 * 只新建一张表，不改动任何既有列、不重建表，用户已有账单与反馈数据完全不受影响。
 */
val MIGRATION_5_6 = object : Migration(5, 6) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS manual_capture_pages (
                page_hash TEXT NOT NULL PRIMARY KEY,
                package_name TEXT NOT NULL,
                sample_count INTEGER NOT NULL,
                first_seen_at INTEGER NOT NULL,
                last_seen_at INTEGER NOT NULL,
                learned INTEGER NOT NULL,
                auto_trigger_count INTEGER NOT NULL,
                last_auto_at INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_manual_capture_pages_package_name " +
                "ON manual_capture_pages (package_name)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_manual_capture_pages_last_seen_at " +
                "ON manual_capture_pages (last_seen_at)"
        )
    }
}
