package com.azu.bookkeeper.domain.usecase.bill

import com.azu.bookkeeper.core.AppError
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillSource
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.repository.BillRepository
import javax.inject.Inject

/** 新增账单：参数校验后走事务单一写入口。 */
class AddBillUseCase @Inject constructor(
    private val repository: BillRepository
) {

    suspend operator fun invoke(bill: Bill): Result<Long> {
        validate(bill)?.let { return Result.Error(it) }
        val now = DateTimeUtils.nowMillis()
        return repository.addWithBalanceTx(bill.copy(createAt = now, updateAt = now))
    }

    internal fun validate(bill: Bill): AppError? = BillValidation.validate(bill)
}
