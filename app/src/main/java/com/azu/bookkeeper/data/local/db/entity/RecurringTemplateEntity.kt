package com.azu.bookkeeper.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 周期账单模板（R04 / v1.6.3）。
 *
 * 模板只描述「怎么重复」；每次实际入账仍写普通账单（bills），并单独在
 * recurring_occurrences 里按 (template_id, occurrence_date) 唯一登记。
 * 由模板生成的账单 cycleType 固定为 NONE，不会被当成新模板再次展开。
 */
@Entity(
    tableName = "recurring_templates",
    indices = [
        Index(value = ["book_id"], name = "index_recurring_templates_book_id"),
        Index(value = ["enabled"], name = "index_recurring_templates_enabled")
    ]
)
@Serializable
data class RecurringTemplateEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "template_id") val templateId: Long = 0L,
    @ColumnInfo(name = "book_id") val bookId: Long,
    @ColumnInfo(name = "bill_type") val billType: Int = 0,
    @ColumnInfo(name = "amount_fen") val amountFen: Long,
    @ColumnInfo(name = "category_id") val categoryId: Long = 0L,
    @ColumnInfo(name = "account_from") val accountFrom: Long = 0L,
    @ColumnInfo(name = "account_to") val accountTo: Long = 0L,
    val remark: String = "",
    @ColumnInfo(name = "cycle_type") val cycleType: Int,
    /** 原始锚点时间：所有周期日期都从这一天按本地日历推算，避免 31 日逐月漂移。 */
    @ColumnInfo(name = "anchor_time") val anchorTime: Long,
    /** 截止时间；0 表示无截止日期，非 0 时截止当天仍会生成。 */
    @ColumnInfo(name = "end_time") val endTime: Long = 0L,
    /** 用户创建/编辑的那笔原始账单 id；用于再次编辑时定位同一模板。 */
    @ColumnInfo(name = "anchor_bill_id") val anchorBillId: Long = 0L,
    val enabled: Boolean = true,
    val source: Int = 0,
    @ColumnInfo(name = "last_error") val lastError: String = "",
    @ColumnInfo(name = "create_at") val createAt: Long = 0L,
    @ColumnInfo(name = "update_at") val updateAt: Long = 0L
)
