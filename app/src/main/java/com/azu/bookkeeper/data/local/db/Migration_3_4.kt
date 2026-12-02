package com.azu.bookkeeper.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库迁移 v3 → v4（少花点儿 v1.4.2，误报反馈持久化）。
 *
 * 只新建一张表 recognition_feedback，**不修改任何既有表结构**——用户已有账单、
 * 手动记账、v1.4.0 三张新架构表的数据完全不受影响。
 * 表与三个索引均使用 IF NOT EXISTS 保证幂等。
 *
 * 注意：字段名与 RecognitionFeedbackEntity 逐项对齐（主键未标注 @ColumnInfo，
 * 故列名沿用 Room 默认的 rowId）；索引名沿用 Room 的默认命名，确保迁移后的
 * 实际 schema 与 Room 期望一致。
 *
 * 不存 text_preview（隐私 + 体积控制），只留 page_hash 与结构化标识。
 */
val MIGRATION_3_4 = object : Migration(3, 4) {

    override fun migrate(db: SupportSQLiteDatabase) {

        // ---------- recognition_feedback ----------
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS recognition_feedback (
                rowId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                page_hash TEXT NOT NULL,
                package_name TEXT NOT NULL,
                platform_id TEXT NOT NULL DEFAULT '',
                signature_id TEXT NOT NULL DEFAULT '',
                source_page TEXT NOT NULL DEFAULT '',
                bill_id INTEGER NOT NULL DEFAULT 0,
                feedback_type TEXT NOT NULL DEFAULT 'wrong',
                event_time INTEGER NOT NULL,
                app_version TEXT NOT NULL DEFAULT ''
            )"""
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_recognition_feedback_page_hash ON recognition_feedback (page_hash)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_recognition_feedback_signature_id ON recognition_feedback (signature_id)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_recognition_feedback_event_time ON recognition_feedback (event_time)"
        )
    }
}
