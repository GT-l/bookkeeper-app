package com.azu.bookkeeper.domain.repository

import com.azu.bookkeeper.core.Result

/** 备份文件元信息。 */
data class BackupFileInfo(
    val path: String,
    val fileName: String,
    val sizeBytes: Long,
    val createdAt: Long
)

/** 恢复前的备份包检查结果（不触碰数据库）。 */
data class BackupInspection(
    val version: Int,
    val exportedAt: Long,
    val books: Int,
    val bills: Int,
    val accounts: Int,
    val categories: Int,
    val attachments: Int,
    /** 备份包本身缺失、恢复时不会清空而会保留现状的类别（旧版 v1 包）。 */
    val missingSections: List<String> = emptyList(),
    /** 备份时登记但当前设备已不存在的附件数量。 */
    val missingAttachments: Int = 0
)

/** 一次恢复的结果摘要。 */
data class RestoreOutcome(
    val fromVersion: Int,
    val restoredBooks: Int,
    val restoredBills: Int,
    val restoredAccounts: Int,
    /** 旧版备份未覆盖、因此保持现状的表类别。 */
    val preservedSections: List<String> = emptyList(),
    /** 备份清单里登记、但当前设备找不到文件的附件数。 */
    val missingAttachments: Int = 0
)

interface BackupRepository {

    /** 全账本加密备份，返回文件路径。 */
    suspend fun createBackup(): Result<String>

    /**
     * R01/R02：只读校验备份文件——私密目录/导入临时目录之内、可解密、版本受支持、
     * 外键与余额自洽；不修改数据库，供覆盖确认前展示与拦截。
     */
    suspend fun inspectBackup(path: String): Result<BackupInspection>

    /** 从加密备份恢复（覆盖前二次确认由 UI 负责）；失败整体回滚。 */
    suspend fun restoreBackup(path: String): Result<RestoreOutcome>

    suspend fun listBackups(): Result<List<BackupFileInfo>>

    suspend fun deleteBackup(path: String): Result<Unit>

    /** 把 SAF 选中的外部 .bak 复制到独立临时目录（保留原文件名），返回临时路径。 */
    suspend fun importBackupFile(uriString: String): Result<String>

    /** 清理外部导入的临时副本（取消 / 失败时调用，不影响私有 backups 列表）。 */
    suspend fun discardImportedBackup(path: String): Result<Unit>
}
