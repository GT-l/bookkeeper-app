package com.azu.bookkeeper.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库迁移 v9 → v10（v1.6.3，R04 周期账单模板与发生记录分离）。
 *
 * 只新建两张表 + 四个索引，不改既有 bills 结构；旧账单里 cycle_type != 0 的记录
 * 迁移为模板（anchor = 原 bill_time，end = 原 cycle_end_time），但 `enabled = 0`：
 * 旧版从未真正执行过周期，若默认启用会按历史锚点一口气补跑大量陈年账单。
 * 用户在编辑页重新保存该账单（syncFromBill）后会重新启用模板。
 */
val MIGRATION_9_10 = object : Migration(9, 10) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS recurring_templates (
                template_id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                book_id INTEGER NOT NULL,
                bill_type INTEGER NOT NULL,
                amount_fen INTEGER NOT NULL,
                category_id INTEGER NOT NULL,
                account_from INTEGER NOT NULL,
                account_to INTEGER NOT NULL,
                remark TEXT NOT NULL,
                cycle_type INTEGER NOT NULL,
                anchor_time INTEGER NOT NULL,
                end_time INTEGER NOT NULL,
                anchor_bill_id INTEGER NOT NULL,
                enabled INTEGER NOT NULL,
                source INTEGER NOT NULL,
                last_error TEXT NOT NULL,
                create_at INTEGER NOT NULL,
                update_at INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_recurring_templates_book_id " +
                "ON recurring_templates (book_id)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_recurring_templates_enabled " +
                "ON recurring_templates (enabled)"
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS recurring_occurrences (
                occurrence_id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                template_id INTEGER NOT NULL,
                occurrence_date TEXT NOT NULL,
                bill_id INTEGER NOT NULL,
                status INTEGER NOT NULL,
                created_at INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS index_recurring_occurrences_template_date " +
                "ON recurring_occurrences (template_id, occurrence_date)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_recurring_occurrences_bill_id " +
                "ON recurring_occurrences (bill_id)"
        )
        db.execSQL(
            """INSERT INTO recurring_templates (
                book_id, bill_type, amount_fen, category_id, account_from, account_to,
                remark, cycle_type, anchor_time, end_time, anchor_bill_id, enabled,
                source, last_error, create_at, update_at
            )
            SELECT
                book_id, bill_type, amount_fen, category_id, account_from, account_to,
                remark, cycle_type, bill_time, cycle_end_time, bill_id, 0,
                source, '', create_at, update_at
            FROM bills WHERE cycle_type != 0"""
        )
    }
}
