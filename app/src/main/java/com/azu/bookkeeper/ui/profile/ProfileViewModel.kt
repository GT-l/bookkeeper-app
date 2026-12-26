package com.azu.bookkeeper.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.domain.model.ReportEntry
import com.azu.bookkeeper.domain.model.BillSource
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.Book
import com.azu.bookkeeper.domain.model.CategoryKind
import com.azu.bookkeeper.domain.repository.AccountRepository
import com.azu.bookkeeper.domain.repository.BillRepository
import com.azu.bookkeeper.domain.repository.BookRepository
import com.azu.bookkeeper.domain.repository.BudgetRepository
import com.azu.bookkeeper.domain.repository.CategoryRepository
import com.azu.bookkeeper.domain.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * 「我的」页数据：不只看当月，而是把「你记了多久、一共记了多少、多少是自动记的」摊开。
 *
 * 取数原则：
 * - 账单/账户/预算都走既有仓储的 Flow，数据库一变（记一笔、删一笔）页面立刻跟着变；
 * - 账单聚合与分类名称分开订阅，改名时只更新展示；
 * - 任何一路 Flow 抛异常都只置空这一块，不让整页崩掉。
 */
@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val bookRepository: BookRepository,
    private val billRepository: BillRepository,
    private val accountRepository: AccountRepository,
    private val categoryRepository: CategoryRepository,
    private val budgetRepository: BudgetRepository
) : ViewModel() {

    /** 本月支出构成的一行（分类名 + 金额 + 占比）。 */
    data class CategorySlice(
        val name: String,
        val amountFen: Long,
        val ratio: Float
    )

    data class UiState(
        val bookId: Long = 0L,
        val bookName: String = "",
        val bookCount: Int = 0,
        val accountCount: Int = 0,
        val netAssetFen: Long = 0L,
        val monthIncomeFen: Long = 0L,
        val monthExpenseFen: Long = 0L,
        val totalBills: Int = 0,
        val autoBills: Int = 0,
        val recordDays: Int = 0,
        val firstBillTime: Long = 0L,
        val budgetLimitFen: Long = 0L,
        val topCategories: List<CategorySlice> = emptyList(),
        val message: String? = null
    ) {
        /** 本月结余（收入 - 支出）。 */
        val monthBalanceFen: Long get() = monthIncomeFen - monthExpenseFen

        /** 自动记账占比 0~100，用于文案「其中 N% 是自动记的」。 */
        val autoPercent: Int
            get() = if (totalBills <= 0) 0 else (autoBills * 100 / totalBills)

        /** 预算已用百分比（0~100+，超支可大于 100）。 */
        val budgetUsedPercent: Int
            get() = if (budgetLimitFen <= 0L) 0 else ((monthExpenseFen * 100) / budgetLimitFen).toInt()

        val hasBudget: Boolean get() = budgetLimitFen > 0L
    }

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val books = bookRepository.observeAll().catch { e ->
                Timber.w(e, "profile: observe books failed")
                emit(emptyList<Book>())
            }
            combine(settings.defaultBookId, books) { preferred, all ->
                val book = all.firstOrNull { it.bookId == preferred }
                    ?: all.firstOrNull { it.isDefault }
                    ?: all.firstOrNull()
                val id = book?.bookId ?: 0L
                _uiState.update { old ->
                    val state = if (old.bookId == id) old else UiState(bookId = id)
                    state.copy(bookCount = all.size, bookName = book?.name.orEmpty())
                }
                id
            }.distinctUntilChanged().collectLatest { id ->
                if (id > 0L) observeAll(id)
            }
        }
    }

    /** 切换账本会取消上一次的全部订阅。 */
    private suspend fun observeAll(bookId: Long) = coroutineScope {
        launch {
            accountRepository.observeAll(bookId)
                .catch { e ->
                    Timber.w(e, "profile: observe accounts failed")
                    emit(emptyList())
                }
                .collect { accounts ->
                    _uiState.update {
                        if (it.bookId != bookId) it else it.copy(
                            accountCount = accounts.count { account -> account.enabled },
                            netAssetFen = accounts.filter { account -> account.enabled }
                                .sumOf { account -> account.netBalanceFen }
                        )
                    }
                }
        }
        launch {
            budgetRepository.observeByBookAndMonth(bookId, DateTimeUtils.monthKey(DateTimeUtils.nowMillis()))
                .catch { e ->
                    Timber.w(e, "profile: observe budget failed")
                    emit(null)
                }
                .collect { budget ->
                    _uiState.update { if (it.bookId != bookId) it else it.copy(budgetLimitFen = budget?.effectiveTotalLimitFen ?: 0L) }
                }
        }
        launch {
            val totals = billRepository.observeReportEntries(bookId, Long.MIN_VALUE, Long.MAX_VALUE)
                .catch { e ->
                    Timber.w(e, "profile: observe bills failed")
                    emit(emptyList())
                }
                .map { rows -> withContext(Dispatchers.Default) { summarize(rows) } }
            val names = categoryRepository.observeByBook(bookId, CategoryKind.EXPENSE)
                .map { categories -> categories.associate { it.categoryId to it.name } }
                .catch { e ->
                    Timber.w(e, "profile: observe categories failed")
                    emit(emptyMap())
                }
            combine(totals, names) { summary, categories -> summary to categories }
                .collect { (summary, categories) ->
                    _uiState.update { state ->
                        if (state.bookId != bookId) state else state.copy(
                            monthExpenseFen = summary.expense,
                            monthIncomeFen = summary.income,
                            totalBills = summary.count,
                            autoBills = summary.auto,
                            recordDays = summary.days,
                            firstBillTime = summary.first,
                            topCategories = summary.top.map { (id, amount) ->
                                CategorySlice(categories[id] ?: "未分类", amount,
                                    if (summary.expense <= 0L) 0f else amount.toFloat() / summary.expense)
                            }
                        )
                    }
                }
        }
    }

    private data class Summary(
        val expense: Long, val income: Long, val count: Int, val auto: Int,
        val days: Int, val first: Long, val top: List<Pair<Long, Long>>
    )

    /** 把整本账单折成「累计 / 本月 / 天数 / Top 分类」四块，只遍历一次（v1.3.39）。 */
    private fun summarize(allBills: List<ReportEntry>): Summary {
        val now = DateTimeUtils.nowMillis()
        val monthStart = DateTimeUtils.startOfMonth(now)
        val monthEnd = DateTimeUtils.endOfMonth(now)
        var monthExpense = 0L
        var monthIncome = 0L
        var totalBills = 0
        var autoBills = 0
        var firstBillTime = Long.MAX_VALUE
        val days = HashSet<Long>()
        val categorySums = HashMap<Long, Long>()
        for (bill in allBills) {
            // 与统计页口径一致：余额校准生成的 ADJUSTMENT 流水不是真实收支，转账也不算进「花在哪」
            if (bill.amountFen <= 0L || bill.isAdjustment || bill.billType == BillType.TRANSFER) continue
            totalBills++
            if (bill.source == BillSource.AUTO_CAPTURE) autoBills++
            if (bill.billTime < firstBillTime) firstBillTime = bill.billTime
            days.add(DateTimeUtils.startOfDay(bill.billTime))
            if (bill.billTime < monthStart || bill.billTime > monthEnd) continue
            when (bill.billType) {
                BillType.EXPENSE -> {
                    monthExpense += bill.amountFen
                    if (bill.categoryId > 0L) {
                        categorySums[bill.categoryId] =
                            (categorySums[bill.categoryId] ?: 0L) + bill.amountFen
                    }
                }
                BillType.INCOME -> monthIncome += bill.amountFen
                else -> Unit
            }
        }

        val top = categorySums.entries.sortedWith(
            compareByDescending<Map.Entry<Long, Long>> { it.value }.thenBy { it.key }
        ).take(3).map { it.toPair() }
        return Summary(monthExpense, monthIncome, totalBills, autoBills, days.size,
            if (firstBillTime == Long.MAX_VALUE) 0L else firstBillTime, top)
    }

    fun consumeMessage() = _uiState.update { it.copy(message = null) }
}
