package com.azu.bookkeeper.domain.usecase.bill

import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.repository.BillRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/** 观察账本账单列表（按时间倒序，UI 只读 Flow）。 */
class ObserveBillsUseCase @Inject constructor(
    private val repository: BillRepository
) {

    operator fun invoke(bookId: Long): Flow<List<Bill>> = repository.observeBills(bookId)

    /**
     * 首页分页（v1.3.39）：只订阅最新 [limit] 条，多取一条由调用方判断「还有没有更多」。
     *
     * 旧路径属于「全量读入再分页」：账本几千条历史时，每次写库都要把整本重新映射成
     * Domain（每行两次 JSON 解析），并把整份列表推给 Compose 重组。
     */
    operator fun invoke(bookId: Long, limit: Int): Flow<List<Bill>> =
        repository.observeRecentBills(bookId, limit)
}
