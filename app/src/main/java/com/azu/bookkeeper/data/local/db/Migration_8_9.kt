package com.azu.bookkeeper.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库迁移 v8 → v9（v1.5.9：彻底下线标签功能）。
 *
 * v1.5.9 起 App 不再提供标签入口：标签管理页、统计页「标签统计」页签、账单编辑里的
 * 标签选择、导出/导入的标签字段全部移除。升级时把用户此前创建的标签数据一并清空：
 * - `tags`：用户建过的所有标签；
 * - `bill_tag_cross_ref`：账单 ↔ 标签关联（旧结构遗留，一并清理）；
 * - `bills.tag_ids_json`：账单记录上的标签 id 列表，统一重置成 `[]`。
 *
 * 只清标签相关数据，账单、分类、账户、预算等一律不动。表结构保持不变
 * （Room 实体未删除，避免老备份恢复时表缺失），只是表内数据清空、UI 不再写入。
 */
val MIGRATION_8_9 = object : Migration(8, 9) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DELETE FROM bill_tag_cross_ref")
        db.execSQL("DELETE FROM tags")
        db.execSQL("UPDATE bills SET tag_ids_json = '[]' WHERE tag_ids_json != '[]'")
    }
}
