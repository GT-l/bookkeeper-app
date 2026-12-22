package com.azu.bookkeeper.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 页面签名表（v1.4.0 新增，Migration 2→3）。
 *
 * 每条签名描述"一个具体平台 + 一个具体场景"的页面特征，匹配引擎按
 * forbidden_any → required_all（status → amount → structure）顺序判定。
 *
 * required_all 三个类别各自是 JSON 数组字符串（每个元素是一个正则模式，
 * 命中一个即算该类别满足）。三个类别**必须同时**满足才放行。
 *
 * verified=false 的签名永远不会自动入账——观察模式用。
 * confidence_threshold 默认 0.8，低于此值进人工确认。
 */
@Entity(
    tableName = "page_signatures",
    indices = [
        Index(value = ["platform_id"], name = "index_signature_platform"),
        Index(value = ["enabled", "verified"], name = "index_signature_enabled_verified"),
        Index(value = ["signature_id"], unique = true, name = "index_signature_id_unique")
    ]
)
@Serializable
data class PageSignatureEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "row_id")
    val rowId: Long = 0L,

    @ColumnInfo(name = "signature_id")
    val signatureId: String,

    @ColumnInfo(name = "platform_id")
    val platformId: String,

    @ColumnInfo(name = "package_name")
    val packageName: String,

    @ColumnInfo(name = "scene")
    val scene: String,

    /** JSON 数组，命中任一即禁止进入该签名；空数组 = 无禁止条件 */
    @ColumnInfo(name = "forbidden_any_json")
    val forbiddenAnyJson: String = "[]",

    /** required_all.status_regex：交易成功状态词（JSON 数组） */
    @ColumnInfo(name = "required_status_json")
    val requiredStatusJson: String,

    /** required_all.amount_regex：金额语义词（JSON 数组） */
    @ColumnInfo(name = "required_amount_json")
    val requiredAmountJson: String,

    /** required_all.structure_regex：交易结构词（JSON 数组） */
    @ColumnInfo(name = "required_structure_json")
    val requiredStructureJson: String,

    /** optional_boost：辅助信号（JSON 数组），不允许代替 required_all */
    @ColumnInfo(name = "optional_boost_json")
    val optionalBoostJson: String = "[]",

    /** 对应 Parser 全限定类名，运行时反射加载 */
    @ColumnInfo(name = "parser")
    val parser: String,

    @ColumnInfo(name = "auto_commit")
    val autoCommit: Boolean = false,

    /** 'income' / 'expense' / 'neutral' / 'unknown' */
    @ColumnInfo(name = "direction")
    val direction: String = "unknown",

    @ColumnInfo(name = "version")
    val version: Int = 1,

    @ColumnInfo(name = "enabled")
    val enabled: Boolean = false,

    /** 必须有真实样本验证才能置 true */
    @ColumnInfo(name = "verified")
    val verified: Boolean = false,

    @ColumnInfo(name = "parser_version")
    val parserVersion: String = "1.0",

    @ColumnInfo(name = "confidence_threshold")
    val confidenceThreshold: Float = 0.8f,

    @ColumnInfo(name = "create_at")
    val createAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "last_verified_at")
    val lastVerifiedAt: Long = 0L
)
