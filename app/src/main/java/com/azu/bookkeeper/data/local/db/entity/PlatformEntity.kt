package com.azu.bookkeeper.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 平台注册表（v1.4.0 新增，Migration 2→3）。
 *
 * 每个平台一行：微信/支付宝/云闪付/银行/电商/生活消费。
 * - enabled=false 表示用户侧总开关或代码侧硬闸关闭；
 * - supported_scenes 是 JSON 数组字符串，列出该平台所有候选场景；
 * - 包名可以多个（JSON 数组），同一平台可能有主包 + 独立功能包
 *   （如美团主 App + 美团外卖独立包、抖音主包 + 抖音极速版）。
 */
@Entity(
    tableName = "platform_registry",
    indices = [
        Index(value = ["platform_id"], unique = true, name = "index_platform_id_unique"),
        Index(value = ["enabled"], name = "index_platform_enabled")
    ]
)
@Serializable
data class PlatformEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "row_id")
    val rowId: Long = 0L,

    @ColumnInfo(name = "platform_id")
    val platformId: String,

    @ColumnInfo(name = "platform_name")
    val platformName: String,

    /** JSON 数组字符串，形如 '["com.tencent.mm"]' */
    @ColumnInfo(name = "package_names_json")
    val packageNamesJson: String,

    @ColumnInfo(name = "enabled")
    val enabled: Boolean = true,

    /** JSON 数组字符串，形如 '["payment_success", "merchant_pay", ...]' */
    @ColumnInfo(name = "supported_scenes_json")
    val supportedScenesJson: String = "[]",

    @ColumnInfo(name = "platform_version")
    val platformVersion: String = "",

    /** ISO 8601 或 unix ms，表示该平台最后一次有真实样本验证时间 */
    @ColumnInfo(name = "last_verified_at")
    val lastVerifiedAt: Long = 0L,

    @ColumnInfo(name = "create_at")
    val createAt: Long = System.currentTimeMillis()
)
