package com.azu.bookkeeper.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azu.bookkeeper.BuildConfig
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.domain.model.Account
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.Book
import com.azu.bookkeeper.domain.model.MonthTotals
import com.azu.bookkeeper.domain.repository.AccountRepository
import com.azu.bookkeeper.domain.repository.BillRepository
import com.azu.bookkeeper.domain.repository.BookRepository
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.domain.usecase.bill.DeleteBillUseCase
import com.azu.bookkeeper.domain.usecase.bill.InstantBillCreator
import com.azu.bookkeeper.domain.usecase.bill.ObserveBillsUseCase
import com.azu.bookkeeper.domain.usecase.feedback.MisrecordRequest
import com.azu.bookkeeper.domain.usecase.feedback.ReportMisrecordUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/** 首页状态：日期分组 + 当日收支合计 + 分页可见条数。 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val observeBills: ObserveBillsUseCase,
    private val billRepository: BillRepository,
    private val bookRepository: BookRepository,
    private val accountRepository: AccountRepository,
    private val settings: SettingsRepository,
    private val instantBillCreator: InstantBillCreator,
    private val deleteBillUseCase: DeleteBillUseCase,
    private val reportMisrecord: ReportMisrecordUseCase,
    private val settingsDataStore: com.azu.bookkeeper.data.local.datastore.SettingsDataStore
) : ViewModel() {

    data class DayGroup(
        val dayStart: Long,
        val incomeFen: Long,
        val expenseFen: Long,
        val bills: List<Bill>
    )

    data class UiState(
        val bookId: Long = 0L,
        val books: List<Book> = emptyList(),
        val accounts: List<Account> = emptyList(),
        /** 当前可见窗口（最新 [pageLimit] 条）；不再是整本账单。 */
        val bills: List<Bill> = emptyList(),
        /** 数据库里是否还有更早的账单（决定「加载更多」显示与否）。 */
        val hasMore: Boolean = false,
        /** C1：折叠状态只影响 UI 展示，不参与 incomeFen / expenseFen 全局统计。 */
        val collapsedMonths: Set<String> = emptySet(),
        val collapsedDays: Set<Long> = emptySet(),
        val message: String? = null,
        val monthIncomeFen: Long = 0L,
        val monthExpenseFen: Long = 0L
    ) {
        /**
         * 分组结果（v1.3.9 性能修复，v1.3.39 起只对可见窗口计算）。
         *
         * 旧实现是 `get()` 派生属性：**每次访问**都会 `take + groupBy + 两次 filter + sumOf`，
         * 而首页一次重组会访问 2~3 次（标题计数、概览卡、列表），账单几百条时每次切页
         * 都要白白分配几十个临时 List —— 这是「上下滑动不流畅」的主要来源。
         *
         * 现在改为构造时算一次（单次遍历、无中间集合）。`copy()` 会走主构造器，
         * 因此 bills / 折叠状态变化时仍会即时重算，语义不变。
         */
        val dayGroups: List<DayGroup> = buildDayGroups(bills)

        /** 当前可见范围内的收支合计，同样只算一次。 */
        val incomeFen: Long = dayGroups.sumOf { it.incomeFen }
        val expenseFen: Long = dayGroups.sumOf { it.expenseFen }
    }

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    /**
     * 当前页大小（v1.3.39）。
     *
     * 旧实现先读全量再 `take(visibleCount)`；现在页大小变化会重新发起一次带 LIMIT 的查询，
     * 内存与映射成本始终只和「看得到的条数」有关。
     */
    private val pageLimit = MutableStateFlow(PAGE_SIZE)

    /** 当前账本的数据订阅任务；切换账本时取消重建，避免跨账本串流。 */
    private var dataJob: Job? = null

    init {
        // C1：折叠状态独立收集，只更新 UI 状态，不触发账单重新查询 / 不碰全局统计
        viewModelScope.launch {
            settingsDataStore.collapsedMonths.collect { set ->
                _uiState.update { it.copy(collapsedMonths = set) }
            }
        }
        viewModelScope.launch {
            settingsDataStore.collapsedDays.collect { set ->
                _uiState.update { it.copy(collapsedDays = set) }
            }
        }
        viewModelScope.launch {
            bookRepository.observeAll()
                .catch { e ->
                    // 库损坏等异常不允许沿协程炸掉进程：置空并由 CrashGuard 在下次启动自愈
                    Timber.w(e, "observe books failed")
                    emit(emptyList())
                }
                .collect { books ->
                    _uiState.update { it.copy(books = books) }
                }
        }
        viewModelScope.launch {
            settings.defaultBookId.collect { preferred ->
                val resolved = if (preferred > 0L) preferred else {
                    bookRepository.findDefault().getOrNull()?.bookId
                        ?: bookRepository.observeAll().first().firstOrNull()?.bookId
                        ?: 0L
                }
                pageLimit.value = PAGE_SIZE
                _uiState.update {
                    it.copy(
                        bookId = resolved,
                        bills = emptyList(),
                        hasMore = false,
                        monthIncomeFen = 0L,
                        monthExpenseFen = 0L
                    )
                }
                dataJob?.cancel()
                if (resolved > 0L) observeBook(resolved)
            }
        }
    }

    /**
     * 订阅单个账本：账户、自然月合计、可见窗口三路各自独立协程。
     *
     * 三路必须并行收集（Flow.collect 永不返回）：旧实现曾把账单流串在账户流之后，
     * 导致数据库变更推送全部丢失（「记完账首页不更新」）。
     */
    /**
     * v1.4.1：概览月份不再是「进入账本时算一次」的常量。
     *
     * 旧实现把 monthStart/monthEnd 捕获进闭包，App 常驻跨过自然月零点后，
     * Flow 仍按上月区间聚合 → 首页「本月支出」一直显示上月数字，只有杀进程或切账本才更新。
     * 现在月份是 StateFlow，回到前台由 [refreshMonthIfNeeded] 刷新，flatMapLatest 自动换绑查询。
     */
    private val currentMonthStart = MutableStateFlow(
        DateTimeUtils.startOfMonth(DateTimeUtils.nowMillis())
    )

    /** 从后台回到前台时调用：跨月后把概览聚合区间切到当前自然月。 */
    fun refreshMonthIfNeeded() {
        val start = DateTimeUtils.startOfMonth(DateTimeUtils.nowMillis())
        if (currentMonthStart.value != start) {
            currentMonthStart.value = start
            _uiState.update { it.copy(monthIncomeFen = 0L, monthExpenseFen = 0L) }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeBook(bookId: Long) {
        dataJob = viewModelScope.launch {
            launch {
                accountRepository.observeAll(bookId)
                    .catch { e ->
                        Timber.w(e, "observe accounts failed")
                        emit(emptyList())
                    }
                    .collect { accounts ->
                        _uiState.update { it.copy(accounts = accounts) }
                    }
            }
            launch {
                // v1.3.39：本月收支由 SQLite 聚合，不再把整本账单读进内存求和
                // v1.4.1：月份随时间窗切换，跨月后自动重新订阅新月份
                currentMonthStart
                    .flatMapLatest { start ->
                        billRepository.observeMonthTotals(
                            bookId, start, DateTimeUtils.endOfMonth(start)
                        )
                    }
                    .catch { e ->
                        Timber.w(e, "observe month totals failed")
                        emit(MonthTotals())
                    }
                    .collect { totals ->
                        _uiState.update {
                            it.copy(
                                monthIncomeFen = totals.incomeFen,
                                monthExpenseFen = totals.expenseFen
                            )
                        }
                    }
            }
            launch {
                pageLimit
                    .flatMapLatest { limit -> observeBills(bookId, limit + 1) }
                    .catch { e ->
                        Timber.w(e, "observe bills failed")
                        emit(emptyList())
                    }
                    .collect { rows ->
                        val window = pageWindow(rows, pageLimit.value)
                        _uiState.update {
                            it.copy(bills = window.bills, hasMore = window.hasMore, message = null)
                        }
                    }
            }
        }
    }

    /**
     * 极简记账：一键按默认配置创建占位账单，
     * 成功后回调新账单 ID（首页跳转到详情页让用户长按就地补全）。
     */
    fun createInstantBill(onCreated: (Long) -> Unit) {
        viewModelScope.launch {
            when (val result = instantBillCreator()) {
                is Result.Success -> onCreated(result.data)
                is Result.Error -> _uiState.update { it.copy(message = result.error.userMessage) }
                Result.Loading -> Unit
            }
        }
    }

    fun switchBook(bookId: Long) {
        viewModelScope.launch { settings.setDefaultBookId(bookId) }
    }

    /**
     * 首页滑动删除（契约方法，首页列表 swipe-to-dismiss 调用）。
     *
     * 走 DeleteBillUseCase 的带余额回滚事务（deleteWithBalanceTx），
     * 余额回滚与账单删除在同一事务内完成；失败经 UiState.message 提示，成功由 Flow 自动刷新列表。
     *
     * @param billId 待删除账单 ID；<=0 时直接忽略。
     */
    fun deleteBill(billId: Long) {
        if (billId <= 0L) return
        viewModelScope.launch {
            when (val result = deleteBillUseCase(billId)) {
                is Result.Success -> _uiState.update { it.copy(message = null) }
                is Result.Error -> _uiState.update { it.copy(message = result.error.userMessage) }
                Result.Loading -> Unit
            }
        }
    }

    /**
     * 首页删除弹窗「又记错了！」。
     *
     * 删除这笔账单，同时把它登记进 v1.4.2 已有的误记负反馈闭环
     * （[ReportMisrecordUseCase] → recognition_feedback），不另建记录。
     * 包名 / 原文取自识屏入账时落库的字段，保证页面指纹与自动入账时一致，
     * 该页面的自适应策略才能真正学到这次纠错。
     */
    fun deleteBillAsMisrecord(billId: Long) {
        if (billId <= 0L) return
        val bill = _uiState.value.bills.firstOrNull { it.billId == billId }
        if (bill == null) {
            // 列表已刷新 / 找不到时退回普通删除，至少不把用户的操作卡住
            deleteBill(billId)
            return
        }
        viewModelScope.launch {
            val request = MisrecordRequest(
                billId = billId,
                packageName = bill.sourcePackage,
                rawText = bill.ocrRawText,
                sourcePage = SOURCE_HOME_MISRECORD,
                eventTime = System.currentTimeMillis(),
                appVersion = BuildConfig.VERSION_NAME
            )
            when (val result = reportMisrecord(request)) {
                is Result.Success -> _uiState.update {
                    it.copy(message = "已删除，并记下这次识别错误，后续会更谨慎")
                }
                is Result.Error -> _uiState.update { it.copy(message = result.error.userMessage) }
                Result.Loading -> Unit
            }
        }
    }

    /** 加载更多：扩大 SQL 的 LIMIT，由 flatMapLatest 重新订阅（不会把历史读进内存两次）。 */
    fun loadMore() {
        if (!_uiState.value.hasMore) return
        pageLimit.value += PAGE_SIZE
    }

    /** C1：切换月折叠（yyyy-MM），写入 DataStore，Flow 回推 UI，不重新查库。 */
    fun toggleMonth(month: String) {
        viewModelScope.launch {
            val next = _uiState.value.collapsedMonths.toMutableSet()
            if (!next.add(month)) next.remove(month)
            settingsDataStore.setCollapsedMonths(next)
        }
    }

    /** C1：切换日折叠（dayStart 毫秒）。 */
    fun toggleDay(dayStart: Long) {
        viewModelScope.launch {
            val next = _uiState.value.collapsedDays.toMutableSet()
            if (!next.add(dayStart)) next.remove(dayStart)
            settingsDataStore.setCollapsedDays(next)
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private companion object {
        const val PAGE_SIZE = 30
        const val SOURCE_HOME_MISRECORD = "home_delete_misrecord"
    }
}

/**
 * 按天分组（v1.3.9）：单次遍历完成分组与小计。
 *
 * 依赖 DAO 已按 billTime 倒序返回；同一笔账单只会进一个组。
 * 刻意不用 `groupBy { }` + 两次 `filter` + `sumOf`：那会在每次访问时产生
 * 1 个 Map + N 个 List + 2N 个过滤 List，滚动时反复分配正是卡顿来源。
 */
private fun buildDayGroups(bills: List<Bill>): List<HomeViewModel.DayGroup> {
    if (bills.isEmpty()) return emptyList()
    val groups = ArrayList<HomeViewModel.DayGroup>()
    var currentDay = Long.MIN_VALUE
    var income = 0L
    var expense = 0L
    val items = ArrayList<Bill>()
    fun flush() {
        if (items.isNotEmpty()) {
            groups.add(
                HomeViewModel.DayGroup(
                    dayStart = currentDay,
                    incomeFen = income,
                    expenseFen = expense,
                    bills = ArrayList(items)
                )
            )
            items.clear()
        }
    }
    for (bill in bills) {
        val day = DateTimeUtils.startOfDay(bill.billTime)
        if (day != currentDay) {
            flush()
            currentDay = day
            income = 0L
            expense = 0L
        }
        when (bill.billType) {
            BillType.INCOME -> income += bill.amountFen
            BillType.EXPENSE -> expense += bill.amountFen
            else -> Unit
        }
        items.add(bill)
    }
    flush()
    return groups
}
