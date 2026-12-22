package com.azu.bookkeeper.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 手动识屏页面学习表（v1.5.0 新增，Migration 5→6）。
 *
 * 只记录「用户主动点识屏、且我们成功抽到金额」的页面结构指纹与次数，
 * **不保存页面原文**，与 recognition_feedback 的隐私口径一致。
 *
 * page_hash = PageFingerprint.of(packageName, rawText)，与误报反馈共用同一个键，
 * 这样「学到的页面」和「被用户纠错过的页面」可以直接联动：
 * 误报反馈达到阈值时不再自动触发。
 */
@Entity(
    tableName = "manual_capture_pages",
    indices = [
        Index(value = ["package_name"], name = "index_manual_capture_pages_package_name"),
        Index(value = ["last_seen_at"], name = "index_manual_capture_pages_last_seen_at")
    ]
)
@Serializable
data class ManualCapturePageEntity(
    @PrimaryKey
    @ColumnInfo(name = "page_hash")
    val pageHash: String,

    @ColumnInfo(name = "package_name")
    val packageName: String,

    /** 连续（7 天活跃窗口内）被手动识屏且成功抽取的次数。 */
    @ColumnInfo(name = "sample_count")
    val sampleCount: Int = 0,

    @ColumnInfo(name = "first_seen_at")
    val firstSeenAt: Long = 0L,

    @ColumnInfo(name = "last_seen_at")
    val lastSeenAt: Long = 0L,

    /** 达到学习门槛后置 true；之后同一页面再次出现可直接自动识别。 */
    @ColumnInfo(name = "learned")
    val learned: Boolean = false,

    /** 学习后自动触发过的次数，仅用于诊断与有界清理。 */
    @ColumnInfo(name = "auto_trigger_count")
    val autoTriggerCount: Int = 0,

    @ColumnInfo(name = "last_auto_at")
    val lastAutoAt: Long = 0L
)
