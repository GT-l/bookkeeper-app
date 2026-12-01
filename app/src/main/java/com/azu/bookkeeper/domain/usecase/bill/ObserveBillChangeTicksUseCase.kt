package com.azu.bookkeeper.domain.usecase.bill

import com.azu.bookkeeper.domain.repository.BillRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/**
 * 账单变更节拍（v1.3.39）。
 *
 * 只回答「账本里的账单有没有变」，不携带任何账单内容：常驻通知只需要在变化后
 * 重新取一次聚合数字，没必要为此订阅整本账单（旧实现正是把整份列表读进内存，
 * 再在每次写库后重建一次通知）。
 */
class ObserveBillChangeTicksUseCase @Inject constructor(
    private val repository: BillRepository
) {

    operator fun invoke(bookId: Long): Flow<Unit> =
        repository.observeBillStamp(bookId).map { Unit }
}
