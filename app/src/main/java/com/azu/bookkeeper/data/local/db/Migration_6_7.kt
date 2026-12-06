package com.azu.bookkeeper.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库迁移 v6 → v7（v1.5.1：页面文字逐行标注）。
 *
 * 只新建一张表，不改既有列、不重建旧表，用户账单 / 反馈 / 页面学习数据全部保留。
 */
val MIGRATION_6_7 = object : Migration(6, 7) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS page_text_annotations (
                page_hash TEXT NOT NULL PRIMARY KEY,
                package_name TEXT NOT NULL,
                raw_text TEXT NOT NULL,
                amount_line TEXT NOT NULL,
                purpose_line TEXT NOT NULL,
                remark_line TEXT NOT NULL,
                direction TEXT NOT NULL,
                annotation_count INTEGER NOT NULL,
                first_seen_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                app_version TEXT NOT NULL
            )"""
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_page_text_annotations_package_name " +
                "ON page_text_annotations (package_name)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_page_text_annotations_updated_at " +
                "ON page_text_annotations (updated_at)"
        )
    }
}
