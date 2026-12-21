package com.azu.bookkeeper.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.WorkerParameters
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.domain.usecase.backup.BackupUseCase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first

/** 自动备份：每天由 WorkManager 触发，关闭开关时直接成功退出。 */
@HiltWorker
class AutoBackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val backupUseCase: BackupUseCase,
    private val settings: SettingsRepository
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): WorkResult {
        if (!settings.autoBackupEnabled.first()) return WorkResult.success()
        // 用 isSuccess 属性判断，避免引用 androidx.work 同名嵌套类触发 RestrictedApi 误报
        val result = backupUseCase()
        if (result.isSuccess) {
            settings.setLastBackupAt(DateTimeUtils.nowMillis())
            return WorkResult.success()
        }
        return WorkResult.retry()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "bookkeeper_auto_backup"
    }
}
