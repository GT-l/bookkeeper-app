package com.azu.bookkeeper.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 周期账单发生记录（R04）。唯一索引保证同一模板同一天最多入账一次（同日重跑不重复）。
 * 发生日期按本地日历 yyyy-MM-dd 存储，避免时区 / 固定 24 小时换算漂移。
 */
@Entity(
    tableName = "recurring_occurrences",
    indices = [
        Index(
            value = ["template_id", "occurrence_date"],
            name = "index_recurring_occurrences_template_date",
            unique = true
        ),
        Index(value = ["bill_id"], name = "index_recurring_occurrences_bill_id")
    ]
)
@Serializable
data class RecurringOccurrenceEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "occurrence_id") val occurrenceId: Long = 0L,
    @ColumnInfo(name = "template_id") val templateId: Long,
    @ColumnInfo(name = "occurrence_date") val occurrenceDate: String,
    @ColumnInfo(name = "bill_id") val billId: Long,
    val status: Int = 1,
    @ColumnInfo(name = "created_at") val createdAt: Long = 0L
)
