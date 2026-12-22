package com.azu.bookkeeper.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 误报反馈记录表（v1.4.2 新增，Migration 3→4）。
 *
 * 持久化「该页面识别错了」的用户反馈，供后续按 page_hash 聚合、按 signature_id 复盘。
 * 刻意不存 textPreview（隐私 + 体积控制）：只留哈希与结构化标识。
 */
@Entity(tableName = "recognition_feedback", indices = [
    Index("page_hash"), Index("signature_id"), Index("event_time")
])
@Serializable
data class RecognitionFeedbackEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0L,
    @ColumnInfo(name = "page_hash") val pageHash: String,
    @ColumnInfo(name = "package_name") val packageName: String,
    @ColumnInfo(name = "platform_id") val platformId: String = "",
    @ColumnInfo(name = "signature_id") val signatureId: String = "",
    @ColumnInfo(name = "source_page") val sourcePage: String = "",
    @ColumnInfo(name = "bill_id") val billId: Long = 0L,
    @ColumnInfo(name = "feedback_type") val feedbackType: String = "wrong",
    @ColumnInfo(name = "event_time") val eventTime: Long,
    @ColumnInfo(name = "app_version") val appVersion: String = ""
)
