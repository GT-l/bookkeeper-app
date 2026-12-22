package com.azu.bookkeeper.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 页面文字标注表（v1.5.1 新增，Migration 6→7）。
 *
 * 需求来源：主动识屏失败 / 用户点「记错了」时，把屏幕上识别到的**每一行文字**列出来，
 * 让用户标注哪行是金额、哪行是用途、哪行是备注、这笔是支付还是收款。
 * 标注结果以页面指纹（[pageHash]）为键持久化，下次同一页面出现时作为识别依据；
 * 同时可整体导出为 JSON 配置文件，供后期上传优化算法。
 *
 * 隐私口径：这里**刻意保存识别文字原文**——没有原文就无法作为逐行标注的备选，
 * 也无法导出成训练集。因此：
 * - 只保存识屏链路已经读到的文字，不额外申请权限、不读短信/聊天内容；
 * - 仅存用户主动识屏 / 用户明确点过「记错了」的页面，不做后台静默采集；
 * - 提供一键清空入口（见导出设置页），不上传、不联网。
 */
@Entity(
    tableName = "page_text_annotations",
    indices = [
        Index(value = ["package_name"], name = "index_page_text_annotations_package_name"),
        Index(value = ["updated_at"], name = "index_page_text_annotations_updated_at")
    ]
)
@Serializable
data class PageTextAnnotationEntity(
    /** PageFingerprint.of(packageName, rawText)，与 recognition_feedback / manual_capture_pages 共用口径。 */
    @PrimaryKey
    @ColumnInfo(name = "page_hash")
    val pageHash: String,

    @ColumnInfo(name = "package_name")
    val packageName: String,

    /** 识别到的原始文字（保留换行，逐行展示用）。 */
    @ColumnInfo(name = "raw_text")
    val rawText: String,

    /** 用户标注：金额所在行的原文；空串表示未标注。 */
    @ColumnInfo(name = "amount_line")
    val amountLine: String = "",

    /** 用户标注：用途（商户/商品）所在行的原文。 */
    @ColumnInfo(name = "purpose_line")
    val purposeLine: String = "",

    /** 用户标注：备注所在行的原文。 */
    @ColumnInfo(name = "remark_line")
    val remarkLine: String = "",

    /**
     * v1.5.3 列名沿用（不重建表）；v1.5.4 语义改为「用户选的 App 现有用途（分类）」。
     * 0 / 空串表示未选。下次识屏若页面没有可提示词归类，直接用这个分类，避免落「其他」。
     * 列名保持 purpose_tag_* 只为数据库兼容，存的是 categoryId / category.name。
     */
    @ColumnInfo(name = "purpose_tag_id", defaultValue = "0")
    val purposeTagId: Long = 0L,

    @ColumnInfo(name = "purpose_tag_name", defaultValue = "''")
    val purposeTagName: String = "",

    /** "EXPENSE"（支付）/ "INCOME"（收款）；空串表示用户还没确认方向。 */
    @ColumnInfo(name = "direction")
    val direction: String = "",

    /** 用户累计标注次数（同一页面反复纠错时递增，作为置信权重）。 */
    @ColumnInfo(name = "annotation_count")
    val annotationCount: Int = 0,

    @ColumnInfo(name = "first_seen_at")
    val firstSeenAt: Long = 0L,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = 0L,

    @ColumnInfo(name = "app_version")
    val appVersion: String = ""
)
