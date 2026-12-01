package com.azu.bookkeeper.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库迁移 v2 → v3（少花点儿 v1.4.0，PlatformRegistry + PageSignature + UnknownPage）。
 *
 * 只新建三张表，**不修改任何既有表结构**——用户已有账单、手动记账数据完全不受影响。
 * 所有表都使用 IF NOT EXISTS 保证幂等；加列也先用 PRAGMA 检查再 ALTER。
 *
 * 新建：
 * - platform_registry  平台注册表（微信/支付宝/云闪付/银行/电商/生活消费）
 * - page_signatures     页面签名表（每个平台每个场景一组 required_all 三类词）
 * - unknown_pages       未知页面记录（未命中任何签名时静默入列，不触发 OCR）
 */
val MIGRATION_2_3 = object : Migration(2, 3) {

    override fun migrate(db: SupportSQLiteDatabase) {

        // ---------- platform_registry ----------
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS platform_registry (
                row_id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                platform_id TEXT NOT NULL,
                platform_name TEXT NOT NULL,
                package_names_json TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                supported_scenes_json TEXT NOT NULL DEFAULT '[]',
                platform_version TEXT NOT NULL DEFAULT '',
                last_verified_at INTEGER NOT NULL DEFAULT 0,
                create_at INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS index_platform_id_unique ON platform_registry (platform_id)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_platform_enabled ON platform_registry (enabled)"
        )

        // ---------- page_signatures ----------
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS page_signatures (
                row_id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                signature_id TEXT NOT NULL,
                platform_id TEXT NOT NULL,
                package_name TEXT NOT NULL,
                scene TEXT NOT NULL,
                forbidden_any_json TEXT NOT NULL DEFAULT '[]',
                required_status_json TEXT NOT NULL,
                required_amount_json TEXT NOT NULL,
                required_structure_json TEXT NOT NULL,
                optional_boost_json TEXT NOT NULL DEFAULT '[]',
                parser TEXT NOT NULL,
                auto_commit INTEGER NOT NULL DEFAULT 0,
                direction TEXT NOT NULL DEFAULT 'unknown',
                version INTEGER NOT NULL DEFAULT 1,
                enabled INTEGER NOT NULL DEFAULT 0,
                verified INTEGER NOT NULL DEFAULT 0,
                parser_version TEXT NOT NULL DEFAULT '1.0',
                confidence_threshold REAL NOT NULL DEFAULT 0.8,
                create_at INTEGER NOT NULL,
                last_verified_at INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS index_signature_id_unique ON page_signatures (signature_id)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_signature_platform ON page_signatures (platform_id)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_signature_enabled_verified ON page_signatures (enabled, verified)"
        )

        // ---------- unknown_pages ----------
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS unknown_pages (
                row_id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                platform_id TEXT NOT NULL DEFAULT '',
                package_name TEXT NOT NULL,
                page_title TEXT NOT NULL DEFAULT '',
                text_preview TEXT NOT NULL DEFAULT '',
                page_hash TEXT NOT NULL DEFAULT '',
                event_time INTEGER NOT NULL,
                app_version TEXT NOT NULL DEFAULT '',
                review_status TEXT NOT NULL DEFAULT 'pending',
                rejection_reason TEXT NOT NULL DEFAULT '',
                reviewed_at INTEGER NOT NULL DEFAULT 0,
                approved_signature_id TEXT NOT NULL DEFAULT ''
            )"""
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_unknown_platform ON unknown_pages (platform_id)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_unknown_review_status ON unknown_pages (review_status)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_unknown_time ON unknown_pages (event_time)"
        )
    }
}
