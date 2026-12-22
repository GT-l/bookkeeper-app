package com.azu.bookkeeper.ui.backup

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.getOrDefault
import com.azu.bookkeeper.domain.repository.BackupFileInfo
import com.azu.bookkeeper.domain.repository.BackupInspection
import com.azu.bookkeeper.domain.repository.BackupRepository
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.domain.usecase.backup.BackupUseCase
import com.azu.bookkeeper.domain.usecase.backup.RestoreUseCase
import com.azu.bookkeeper.worker.AutoBackupWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** 备份与恢复状态源：全账本加密包 + 覆盖前二次确认 + 自动备份开关。 */
@HiltViewModel
class BackupViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val backupUseCase: BackupUseCase,
    private val restoreUseCase: RestoreUseCase,
    private val backupRepository: BackupRepository,
    private val settings: SettingsRepository
) : ViewModel() {

    data class UiState(
        val backups: List<BackupFileInfo> = emptyList(),
        val autoBackupEnabled: Boolean = false,
        val lastBackupAt: Long = 0L,
        val pendingRestorePath: String? = null,
        val pendingRestoreName: String = "",
        /** R01：待恢复文件是否来自外部导入的临时副本（取消/失败要清理）。 */
        val pendingRestoreImported: Boolean = false,
        /** R01/R02：恢复前检查结果摘要，展示在确认弹窗里。 */
        val pendingRestoreSummary: String = "",
        val busy: Boolean = false,
        val message: String? = null
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            settings.autoBackupEnabled.collect { enabled ->
                _uiState.update { it.copy(autoBackupEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            _uiState.update { it.copy(lastBackupAt = settings.lastBackupAt.first()) }
        }
        loadBackups()
    }

    fun loadBackups() {
        viewModelScope.launch {
            _uiState.update { it.copy(backups = backupRepository.listBackups().getOrDefault(emptyList())) }
        }
    }

    fun createBackup() {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            when (val result = backupUseCase()) {
                is Result.Success -> {
                    settings.setLastBackupAt(DateTimeUtils.nowMillis())
                    _uiState.update { it.copy(busy = false, message = "备份已创建：${result.data}") }
                }
                is Result.Error -> _uiState.update { it.copy(busy = false, message = result.error.userMessage) }
                Result.Loading -> Unit
            }
            loadBackups()
        }
    }

    /**
     * R01：本地备份列表的「恢复」——直接对私有目录内的原文件做只读检查，不走外部导入，
     * 也不改名。检查（可解密/格式/版本/关联与余额）通过后才弹覆盖确认。
     */
    fun onRestoreLocal(path: String) {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            when (val result = backupRepository.inspectBackup(path)) {
                is Result.Success -> _uiState.update {
                    it.copy(
                        busy = false,
                        pendingRestorePath = path,
                        pendingRestoreName = java.io.File(path).name,
                        pendingRestoreImported = false,
                        pendingRestoreSummary = formatInspection(result.data)
                    )
                }
                is Result.Error -> _uiState.update { it.copy(busy = false, message = result.error.userMessage) }
                Result.Loading -> Unit
            }
        }
    }

    /**
     * R01：SAF 选中的外部备份先复制到独立临时目录（保留原文件名，EncryptedFile 的 AAD
     * 就是文件名），解密/格式/版本检查通过才提示覆盖；失败立即清除临时副本，不动数据库。
     */
    fun onRestorePicked(uriString: String) {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            when (val imported = backupRepository.importBackupFile(uriString)) {
                is Result.Success -> {
                    val tempPath = imported.data
                    when (val inspected = backupRepository.inspectBackup(tempPath)) {
                        is Result.Success -> _uiState.update {
                            it.copy(
                                busy = false,
                                pendingRestorePath = tempPath,
                                pendingRestoreName = java.io.File(tempPath).name,
                                pendingRestoreImported = true,
                                pendingRestoreSummary = formatInspection(inspected.data)
                            )
                        }
                        is Result.Error -> {
                            backupRepository.discardImportedBackup(tempPath)
                            _uiState.update { it.copy(busy = false, message = inspected.error.userMessage) }
                        }
                        Result.Loading -> Unit
                    }
                }
                is Result.Error -> _uiState.update { it.copy(busy = false, message = imported.error.userMessage) }
                Result.Loading -> Unit
            }
        }
    }

    fun confirmRestore() {
        val state = _uiState.value
        val path = state.pendingRestorePath ?: return
        val imported = state.pendingRestoreImported
        _uiState.update { it.copy(busy = true, message = null, pendingRestorePath = null, pendingRestoreSummary = "") }
        viewModelScope.launch {
            val result = restoreUseCase(path)
            // 临时副本用完即删（无论成功失败）；私有备份列表里的原文件不动。
            if (imported) backupRepository.discardImportedBackup(path)
            when (result) {
                is Result.Success -> {
                    val outcome = result.data
                    val extra = buildString {
                        if (outcome.preservedSections.isNotEmpty()) {
                            append("；这是旧版 v${outcome.fromVersion} 备份，未包含：")
                            append(outcome.preservedSections.joinToString("、"))
                            append("，这些数据保持现状")
                        }
                        if (outcome.missingAttachments > 0) {
                            append("；有 ${outcome.missingAttachments} 个附件文件不在本机，无法随备份恢复")
                        }
                    }
                    _uiState.update {
                        it.copy(
                            busy = false,
                            message = "恢复完成（${outcome.restoredBooks} 个账本 / ${outcome.restoredBills} 笔账单 / " +
                                "${outcome.restoredAccounts} 个账户）$extra。请重新启动 App 以刷新全部页面"
                        )
                    }
                }
                is Result.Error -> _uiState.update { it.copy(busy = false, message = result.error.userMessage) }
                Result.Loading -> Unit
            }
            loadBackups()
        }
    }

    fun cancelRestore() {
        val state = _uiState.value
        val path = state.pendingRestorePath
        val imported = state.pendingRestoreImported
        _uiState.update {
            it.copy(pendingRestorePath = null, pendingRestoreSummary = "", pendingRestoreImported = false)
        }
        if (path != null && imported) {
            viewModelScope.launch { backupRepository.discardImportedBackup(path) }
        }
    }

    private fun formatInspection(info: BackupInspection): String = buildString {
        append("备份版本 v${info.version}")
        if (info.exportedAt > 0L) append(" · 导出于 ${DateTimeUtils.format(info.exportedAt)}")
        append("\n包含 ${info.books} 个账本 / ${info.bills} 笔账单 / ${info.accounts} 个账户 / ${info.categories} 个分类")
        if (info.attachments > 0) {
            append(" · 附件清单 ${info.attachments} 个")
            if (info.missingAttachments > 0) append("（其中 ${info.missingAttachments} 个文件当前不在本机）")
        }
        if (info.missingSections.isNotEmpty()) {
            append("\n注意：这是旧版备份，未包含 ${info.missingSections.joinToString("、")}；恢复时这些数据保持现状，不会被清空。")
        }
    }

    fun deleteBackup(path: String) {
        viewModelScope.launch {
            when (val result = backupRepository.deleteBackup(path)) {
                is Result.Success -> _uiState.update { it.copy(message = "备份已删除") }
                is Result.Error -> _uiState.update { it.copy(message = result.error.userMessage) }
                Result.Loading -> Unit
            }
            loadBackups()
        }
    }

    /** 自动备份：每天凌晨触发一次（WorkManager 周期任务 + 初始延迟对齐次日 00:10）。 */
    fun setAutoBackup(enabled: Boolean) {
        viewModelScope.launch {
            settings.setAutoBackupEnabled(enabled)
            _uiState.update { it.copy(autoBackupEnabled = enabled) }
            val workManager = WorkManager.getInstance(context)
            if (enabled) {
                val now = DateTimeUtils.localDateTime(DateTimeUtils.nowMillis())
                val next = now.plusDays(1).withHour(0).withMinute(10).withSecond(0).withNano(0)
                val delayMillis = java.time.Duration.between(now, next).toMillis().coerceAtLeast(0L)
                val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(1, TimeUnit.DAYS)
                    .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                    .setConstraints(Constraints.Builder().build())
                    .build()
                workManager.enqueueUniquePeriodicWork(
                    AutoBackupWorker.UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request
                )
                _uiState.update { it.copy(message = "已开启自动备份：每天 00:10") }
            } else {
                workManager.cancelUniqueWork(AutoBackupWorker.UNIQUE_WORK_NAME)
                _uiState.update { it.copy(message = "已关闭自动备份") }
            }
        }
    }


    fun dismissMessage() = _uiState.update { it.copy(message = null) }
}
