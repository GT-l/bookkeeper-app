package com.azu.bookkeeper.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.WorkerParameters
import com.azu.bookkeeper.core.Result as CoreResult
import com.azu.bookkeeper.domain.repository.RecurringRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.LocalDate

/**
 * 周期账单 Worker（R04）。
 *
 * 不再只扫默认账本、也不再要求 cycleEndTime > now：模板表里所有账本的启用模板都会被补跑，
 * 缺失的周期按本地日历逐日补齐（唯一发生记录保证不重复），失败模板保留错误并触发重试。
 */
@HiltWorker
class RecurringBillWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val recurringRepository: RecurringRepository
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): WorkResult {
        return when (val result = recurringRepository.generateDue(LocalDate.now())) {
            is CoreResult.Success ->
                if (result.data.failedTemplates > 0) WorkResult.retry() else WorkResult.success()
            is CoreResult.Error -> WorkResult.retry()
            CoreResult.Loading -> WorkResult.retry()
        }
    }
}
