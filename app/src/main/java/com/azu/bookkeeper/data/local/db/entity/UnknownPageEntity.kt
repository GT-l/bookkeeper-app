package com.azu.bookkeeper.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 未知页面记录表（v1.4.0 新增，Migration 2→3）。
 *
 * 未命中任何 PageSignature 的页面静默记录在这里——不触发 OCR、不弹窗、不入账。
 * text_preview 最多保存前 200 字（隐私 + 体积控制）。
 * 状态流转：pending → approved | rejected；approved 后要过签名编写 + 真样本验证 + 回归
 * 才能启用，绝不自动生成白名单。
 */
@Entity(
    tableName = "unknown_pages",
    indices = [
        Index(value = ["platform_id"], name = "index_unknown_platform"),
        Index(value = ["review_status"], name = "index_unknown_review_status"),
        Index(value = ["event_time"], name = "index_unknown_time")
    ]
)
@Serializable
data class UnknownPageEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "row_id")
    val rowId: Long = 0L,

    @ColumnInfo(name = "platform_id")
    val platformId: String = "",

    @ColumnInfo(name = "package_name")
    val packageName: String,

    @ColumnInfo(name = "page_title")
    val pageTitle: String = "",

    /** 最多保存前 200 字 */
    @ColumnInfo(name = "text_preview")
    val textPreview: String = "",

    @ColumnInfo(name = "page_hash")
    val pageHash: String = "",

    @ColumnInfo(name = "event_time")
    val eventTime: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "app_version")
    val appVersion: String = "",

    /** pending / approved / rejected / disabled */
    @ColumnInfo(name = "review_status")
    val reviewStatus: String = "pending",

    @ColumnInfo(name = "rejection_reason")
    val rejectionReason: String = "",

    @ColumnInfo(name = "reviewed_at")
    val reviewedAt: Long = 0L,

    @ColumnInfo(name = "approved_signature_id")
    val approvedSignatureId: String = ""
) {
    companion object {
        const val PREVIEW_MAX = 200
        const val STATUS_PENDING = "pending"
        const val STATUS_APPROVED = "approved"
        const val STATUS_REJECTED = "rejected"
        const val STATUS_DISABLED = "disabled"
    }
}
