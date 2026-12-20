package com.azu.bookkeeper.ui.stats

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.getOrDefault
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.Category
import com.azu.bookkeeper.domain.model.CategoryKind
import com.azu.bookkeeper.domain.model.StatisticsBundle
import com.azu.bookkeeper.domain.repository.BillRepository
import com.azu.bookkeeper.domain.repository.BookRepository
import com.azu.bookkeeper.domain.repository.CategoryRepository
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.domain.usecase.bill.PurposeReclassifyUseCase
import com.azu.bookkeeper.domain.usecase.stats.GetStatisticsUseCase
import com.azu.bookkeeper.domain.usecase.stats.StatsGranularity
import com.azu.bookkeeper.ui.stats.component.TrendMode
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 「其他支出」默认分类名：统计下钻到这里时开启自动分类工具。 */
private const val OTHER_EXPENSE_NAME = "其他支出"

/** 统计时间范围。 */
enum class StatsRange(val label: String) {
    TODAY("今日"),
    WEEK("本周"),
    MONTH("本月"),
    YEAR("本年"),
    CUSTOM("自定义");

    companion object {
        val ALL: List<StatsRange> = entries.toList()
    }
}

/** 图表点击后的下钻条件。 */
data class StatsDrillDown(
    val title: String,
    val type: BillType? = null,
    val categoryId: Long? = null,
    val accountId: Long? = null,
    val startMillis: Long = 0L,
    val endMillis: Long = Long.MAX_VALUE
)

/** 其他支出界面「自动分类」的一条建议；accepted=false 表示用户取消了这条识别。 */
data class ReclassifySuggestion(
    val billId: Long,
    val remark: String,
    val amountFen: Long,
    val billTime: Long,
    val categoryId: Long,
    val categoryName: String,
    val reason: String,
    val accepted: Boolean = true
)

/** 其他支出界面的自动分类 / 快速添加状态。 */
data class ReclassifyState(
    val running: Boolean = false,
    val ran: Boolean = false,
    val suggestions: List<ReclassifySuggestion> = emptyList(),
    val selectedIds: Set<Long> = emptySet(),
    val busy: Boolean = false,
    val showPurposePicker: Boolean = false,
    val message: String? = null
)

/** 统计页状态源；转账与余额调整一律不计入收支统计。 */
@HiltViewModel
class StatisticsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val getStatistics: GetStatisticsUseCase,
    private val billRepository: BillRepository,
    private val bookRepository: BookRepository,
    private val categoryRepository: CategoryRepository,
    private val settings: SettingsRepository,
    private val purposeReclassify: PurposeReclassifyUseCase
) : ViewModel() {

    data class UiState(
        val bookId: Long = 0L,
        val bookName: String = "",
        val range: StatsRange = StatsRange.MONTH,
        val granularity: StatsGranularity = StatsGranularity.DAY,
        val trendMode: TrendMode = TrendMode.BAR,
        val tab: Int = 0,
        val customStart: Long = DateTimeUtils.startOfMonth(DateTimeUtils.nowMillis()),
        val customEnd: Long = DateTimeUtils.endOfMonth(DateTimeUtils.nowMillis()),
        /** v1.5.9：点「自定义」弹出的开始/结束日期选择对话框是否显示。 */
        val showCustomRangePicker: Boolean = false,
        val bundle: StatisticsBundle = StatisticsBundle(),
        val categoryNames: Map<Long, String> = emptyMap(),
        val expenseCategories: List<Category> = emptyList(),
        val bills: List<Bill> = emptyList(),
        val drill: StatsDrillDown? = null,
        val drillBills: List<Bill> = emptyList(),
        val reclassify: ReclassifyState = ReclassifyState(),
        val captureRequest: Long = 0L,
        val message: String? = null
    ) {
        val bounds: Pair<Long, Long>
            get() = rangeBounds(range, customStart, customEnd)

        /** 当前下钻是否就是「支出 · 其他支出」（或未分类 categoryId=0）：只有这里显示自动分类工具。 */
        val isOtherExpenseDrill: Boolean
            get() {
                val target = drill ?: return false
                if (target.type != BillType.EXPENSE) return false
                val id = target.categoryId ?: return false
                return id == 0L || categoryNames[id] == OTHER_EXPENSE_NAME
            }

        /** 当前列表里还没被自动分类建议覆盖（或建议被取消）的账单：供多选快速添加用途。 */
        val remainingBills: List<Bill>
            get() {
                val acceptedIds = reclassify.suggestions.filter { it.accepted }.map { it.billId }.toSet()
                return drillBills.filter { it.billId !in acceptedIds }
            }

        fun withCustomRange(start: Long, end: Long): UiState = copy(
            customStart = start,
            customEnd = end,
            range = StatsRange.CUSTOM
        )
    }

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    /**
     * v1.3.38 起底栏不再 saveState/restoreState，统计页每次进入都会重建实例、init 会重跑；
     * 但仍持续监听默认账本：账本一变（含首次收集）就重算，
     * 这样在统计页内换账本时数字会立刻跟着换，不会看到上一本账的数字。
     */
    private var loadJob: Job? = null

    /** 下钻用的「原始流水」：账户明细需要包含转账，统计口径本身则排除。 */
    private var allBills: List<Bill> = emptyList()

    init {
        viewModelScope.launch {
            settings.defaultBookId.collect { preferred ->
                val resolved = preferred.takeIf { it > 0L }
                    ?: bookRepository.findDefault().getOrNull()?.bookId ?: 0L
                val name = bookRepository.findById(resolved).getOrNull()?.name.orEmpty()
                _uiState.update { state ->
                    if (state.bookId == resolved && state.bookName == name) {
                        state
                    } else {
                        state.copy(
                            bookId = resolved,
                            bookName = name,
                            bundle = StatisticsBundle(),
                            bills = emptyList(),
                            drill = null,
                            drillBills = emptyList(),
                            reclassify = ReclassifyState()
                        )
                    }
                }
                scheduleLoad()
            }
        }
    }

    /** tab 复用场景由页面调用，强制按当前账本和筛选条件重算一次。 */
    fun refresh() = scheduleLoad()

    /**
     * 新请求先取消旧请求。快速连点时间范围时，较慢的旧请求若最后写回，
     * 会出现「胶囊选了本年、图表还是本月」的错配，这是典型的竞态问题。
     */
    private fun scheduleLoad() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch { load() }
    }

    fun setRange(range: StatsRange) {
        val granularity = when (range) {
            StatsRange.YEAR -> StatsGranularity.MONTH
            StatsRange.WEEK -> StatsGranularity.DAY
            else -> StatsGranularity.DAY
        }
        _uiState.update { it.copy(range = range, granularity = granularity, drill = null, drillBills = emptyList(), reclassify = ReclassifyState()) }
        scheduleLoad()
    }

    fun openCustomRangePicker() = _uiState.update { it.copy(showCustomRangePicker = true) }

    fun dismissCustomRangePicker() = _uiState.update { it.copy(showCustomRangePicker = false) }

    fun setCustomRange(startMillis: Long, endMillis: Long) {
        val safeStart = DateTimeUtils.startOfDay(minOf(startMillis, endMillis))
        val safeEnd = DateTimeUtils.endOfDay(maxOf(startMillis, endMillis))
        // v1.5.9：区间跨度决定默认粒度，避免选一整年还按天挤成几百根柱子
        val days = DateTimeUtils.daysBetween(safeStart, safeEnd)
        val granularity = when {
            days > 120L -> StatsGranularity.MONTH
            days > 45L -> StatsGranularity.WEEK
            else -> StatsGranularity.DAY
        }
        _uiState.update {
            it.withCustomRange(safeStart, safeEnd).copy(
                granularity = granularity,
                showCustomRangePicker = false,
                drill = null, drillBills = emptyList(), reclassify = ReclassifyState()
            )
        }
        scheduleLoad()
    }

    fun setGranularity(granularity: StatsGranularity) {
        _uiState.update { it.copy(granularity = granularity) }
        scheduleLoad()
    }

    fun setTrendMode(mode: TrendMode) = _uiState.update { it.copy(trendMode = mode) }

    fun setTab(tab: Int) = _uiState.update { it.copy(tab = tab.coerceIn(0, TAB_TITLES.lastIndex)) }

    fun requestScreenshot() = _uiState.update { it.copy(captureRequest = System.currentTimeMillis()) }

    fun saveScreenshot(bitmap: Bitmap) {
        viewModelScope.launch {
            val uri: Uri? = withContext(Dispatchers.IO) {
                runCatching {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "bookkeeper_stats_${System.currentTimeMillis()}.png")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    }
                    context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)?.let { target ->
                        context.contentResolver.openOutputStream(target)?.use { stream ->
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                        }
                        target
                    }
                }.getOrNull()
            }
            // 消费掉本次请求：图表组件是 remember 内部状态，切 tab 后重置为 0，
            // 若不把 captureRequest 归零，新图表会把旧请求当成新的一次，重复往相册写图。
            _uiState.update {
                it.copy(
                    message = if (uri != null) "图表截图已保存到相册" else "截图保存失败，请检查存储权限",
                    captureRequest = 0L
                )
            }
        }
    }

    fun drillCategory(categoryId: Long, type: BillType) {
        val state = _uiState.value
        val name = state.categoryNames[categoryId].orEmpty()
        drill(StatsDrillDown("${type.label} · $name", type = type, categoryId = categoryId))
    }

    fun drillType(type: BillType) {
        drill(StatsDrillDown(type.label, type = type))
    }

    fun drillAccount(accountId: Long) {
        val name = _uiState.value.bundle.accounts.firstOrNull { it.accountId == accountId }?.name.orEmpty()
        drill(StatsDrillDown("账户 · $name", accountId = accountId))
    }

    /** v1.5.9：整块（饼图 + 排行榜）录制失败时清掉请求，避免按钮状态卡住。 */
    fun screenshotFailed() = _uiState.update {
        it.copy(message = "截图失败，请重试", captureRequest = 0L)
    }

    fun drillBucket(index: Int) {
        val state = _uiState.value
        val point = state.bundle.trends.getOrNull(index) ?: return
        val granularity = state.granularity
        val end = when (granularity) {
            StatsGranularity.DAY -> DateTimeUtils.endOfDay(point.bucketStart)
            StatsGranularity.WEEK -> DateTimeUtils.startOfWeek(point.bucketStart) + 7L * 86_400_000L - 1L
            StatsGranularity.MONTH -> DateTimeUtils.endOfMonth(point.bucketStart)
        }
        drill(StatsDrillDown("时间 · ${DateTimeUtils.format(point.bucketStart, "yyyy-MM-dd")}", startMillis = point.bucketStart, endMillis = end))
    }

    fun closeDrill() = _uiState.update {
        it.copy(drill = null, drillBills = emptyList(), reclassify = ReclassifyState())
    }

    fun dismissMessage() = _uiState.update { it.copy(message = null) }

    // ---------- v1.5.5：其他支出界面的自动分类 + 快速添加用途 ----------

    /** 用当前学到的算法重新识别当前其他支出列表里的用途，输出可逐条取消的建议。 */
    fun runAutoClassify() {
        val state = _uiState.value
        val target = state.drill ?: return
        if (!state.isOtherExpenseDrill || state.reclassify.running || state.reclassify.busy) return
        val bills = state.drillBills
        if (bills.isEmpty()) {
            _uiState.update {
                it.copy(reclassify = it.reclassify.copy(message = "当前列表没有其他支出账单"))
            }
            return
        }
        _uiState.update {
            it.copy(
                reclassify = it.reclassify.copy(
                    running = true,
                    ran = true,
                    suggestions = emptyList(),
                    selectedIds = emptySet(),
                    message = null
                )
            )
        }
        viewModelScope.launch {
            val suggestions = runCatching {
                purposeReclassify.suggest(state.bookId, bills, target.categoryId ?: 0L)
            }.getOrNull().orEmpty()
            _uiState.update { current ->
                val byId = current.drillBills.associateBy { it.billId }
                current.copy(
                    reclassify = current.reclassify.copy(
                        running = false,
                        suggestions = suggestions.mapNotNull { item ->
                            val bill = byId[item.billId] ?: return@mapNotNull null
                            ReclassifySuggestion(
                                billId = bill.billId,
                                remark = bill.remark,
                                amountFen = bill.amountFen,
                                billTime = bill.billTime,
                                categoryId = item.categoryId,
                                categoryName = item.categoryName,
                                reason = item.reason
                            )
                        },
                        message = if (suggestions.isEmpty()) {
                            "没有识别出新的用途，可在下方多选后快速添加"
                        } else {
                            "识别出 ${suggestions.size} 笔建议，取消不对的再应用"
                        }
                    )
                )
            }
        }
    }

    /** 单条取消 / 恢复某条识别结果。 */
    fun toggleSuggestion(billId: Long) {
        _uiState.update { current ->
            current.copy(
                reclassify = current.reclassify.copy(
                    suggestions = current.reclassify.suggestions.map { item ->
                        if (item.billId == billId) item.copy(accepted = !item.accepted) else item
                    }
                )
            )
        }
    }

    fun cancelAllSuggestions() {
        _uiState.update { current ->
            current.copy(
                reclassify = current.reclassify.copy(
                    suggestions = current.reclassify.suggestions.map { it.copy(accepted = false) }
                )
            )
        }
    }

    /** 应用勾选确认的识别结果，并把用户的确认写进页面标注（记住用户标注）。 */
    fun applyAcceptedSuggestions() {
        val state = _uiState.value
        if (state.reclassify.busy || state.reclassify.running) return
        val accepted = state.reclassify.suggestions.filter { it.accepted }
        if (accepted.isEmpty()) {
            _uiState.update {
                it.copy(reclassify = it.reclassify.copy(message = "没有勾选要应用的识别结果"))
            }
            return
        }
        val billsById = state.drillBills.associateBy { it.billId }
        _uiState.update { it.copy(reclassify = it.reclassify.copy(busy = true, message = null)) }
        viewModelScope.launch {
            var updated = 0
            var learned = 0
            accepted.groupBy { it.categoryId to it.categoryName }.forEach { (category, items) ->
                val bills = items.mapNotNull { billsById[it.billId] }
                val result = runCatching {
                    purposeReclassify.applyCategory(state.bookId, bills, category.first, category.second)
                }.getOrNull()
                if (result != null) {
                    updated += result.updated
                    learned += result.learned
                }
            }
            val detail = if (learned > 0) "，已记住 $learned 条页面标注" else ""
            _uiState.update { current ->
                current.copy(
                    reclassify = current.reclassify.copy(
                        busy = false,
                        suggestions = emptyList(),
                        selectedIds = emptySet(),
                        message = "已归类 $updated 笔$detail"
                    )
                )
            }
            reloadAndRedrill()
        }
    }

    fun toggleRemainingBill(billId: Long) {
        _uiState.update { current ->
            val selected = current.reclassify.selectedIds
            current.copy(
                reclassify = current.reclassify.copy(
                    selectedIds = if (billId in selected) selected - billId else selected + billId
                )
            )
        }
    }

    /** 全选 / 取消全选下方待归类的账单。 */
    fun toggleSelectAllRemaining() {
        _uiState.update { current ->
            val all = current.remainingBills.map { it.billId }.toSet()
            val selected = current.reclassify.selectedIds
            current.copy(
                reclassify = current.reclassify.copy(
                    selectedIds = if (all.isNotEmpty() && all.all { it in selected }) emptySet() else all
                )
            )
        }
    }

    fun openPurposePicker() {
        if (_uiState.value.reclassify.selectedIds.isEmpty()) {
            _uiState.update {
                it.copy(reclassify = it.reclassify.copy(message = "先勾选要归到同一用途的账单"))
            }
            return
        }
        _uiState.update { it.copy(reclassify = it.reclassify.copy(showPurposePicker = true, message = null)) }
    }

    fun dismissPurposePicker() {
        _uiState.update { it.copy(reclassify = it.reclassify.copy(showPurposePicker = false)) }
    }

    /** 把下方勾选的账单批量归到已有的一个分类（用途），并记住用户标注。 */
    fun applyBatchPurpose(categoryId: Long, categoryName: String) {
        val state = _uiState.value
        if (state.reclassify.busy) return
        val chosen = state.remainingBills.filter { it.billId in state.reclassify.selectedIds }
        if (chosen.isEmpty() || categoryId <= 0L) {
            _uiState.update {
                it.copy(reclassify = it.reclassify.copy(showPurposePicker = false, message = "请先勾选账单"))
            }
            return
        }
        _uiState.update {
            it.copy(
                reclassify = it.reclassify.copy(
                    busy = true, showPurposePicker = false, message = null
                )
            )
        }
        viewModelScope.launch {
            val result = runCatching {
                purposeReclassify.applyCategory(state.bookId, chosen, categoryId, categoryName)
            }.getOrNull()
            val updated = result?.updated ?: 0
            val learned = result?.learned ?: 0
            val detail = if (learned > 0) "，已记住 $learned 条页面标注" else ""
            _uiState.update { current ->
                current.copy(
                    reclassify = current.reclassify.copy(
                        busy = false,
                        selectedIds = emptySet(),
                        suggestions = current.reclassify.suggestions.filterNot { s ->
                            s.billId in state.reclassify.selectedIds
                        },
                        message = "已把 $updated 笔归到「$categoryName」$detail"
                    )
                )
            }
            reloadAndRedrill()
        }
    }

    /** 快速新建一个本账本还没有的支出分类（用途），建好后自动用于批量归类。 */
    fun createAndApplyPurpose(rawName: String) {
        val state = _uiState.value
        val name = rawName.trim()
        if (state.reclassify.busy) return
        if (name.isEmpty()) {
            _uiState.update { it.copy(reclassify = it.reclassify.copy(message = "请输入用途名称")) }
            return
        }
        if (state.reclassify.selectedIds.isEmpty()) {
            _uiState.update {
                it.copy(reclassify = it.reclassify.copy(showPurposePicker = false, message = "请先勾选账单"))
            }
            return
        }
        _uiState.update { it.copy(reclassify = it.reclassify.copy(busy = true, message = null)) }
        viewModelScope.launch {
            val existing = state.expenseCategories.firstOrNull { it.name.trim() == name }
            val categoryId: Long = existing?.categoryId ?: run {
                val maxSort = state.expenseCategories.maxOfOrNull { it.sortOrder } ?: 0
                categoryRepository.insert(
                    Category(bookId = state.bookId, kind = CategoryKind.EXPENSE, name = name, sortOrder = maxSort + 1)
                ).getOrNull() ?: 0L
            }
            if (categoryId <= 0L) {
                _uiState.update {
                    it.copy(reclassify = it.reclassify.copy(busy = false, message = "新建用途失败，请重试"))
                }
                return@launch
            }
            if (existing == null) {
                _uiState.update { current ->
                    current.copy(
                        expenseCategories = current.expenseCategories +
                            Category(categoryId = categoryId, bookId = state.bookId, kind = CategoryKind.EXPENSE, name = name),
                        categoryNames = current.categoryNames + (categoryId to name)
                    )
                }
            }
            _uiState.update { it.copy(reclassify = it.reclassify.copy(busy = false, showPurposePicker = false)) }
            applyBatchPurpose(categoryId, name)
        }
    }

    private fun drill(target: StatsDrillDown) {
        val filtered = filterDrill(target)
        _uiState.update {
            it.copy(drill = target, drillBills = filtered, reclassify = ReclassifyState())
        }
    }

    private fun filterDrill(target: StatsDrillDown): List<Bill> {
        val state = _uiState.value
        // 账户下钻要能看到转账流水；其它下钻仍走「统计口径」列表，避免收支被转账污染。
        val source = if (target.accountId != null) {
            allBills.filter { !it.isAdjustment }
        } else {
            state.bills
        }
        return source.filter { bill ->
            (target.type == null || bill.billType == target.type) &&
                (target.categoryId == null || bill.categoryId == target.categoryId) &&
                (target.accountId == null || bill.accountFrom == target.accountId || bill.accountTo == target.accountId) &&
                bill.billTime in target.startMillis..target.endMillis
        }
    }

    /** 分类修改后重新加载账单与统计，并保持当前下钻条件（其他支出列表即时刷新）。 */
    private suspend fun reloadAndRedrill() {
        val target = _uiState.value.drill ?: return
        load()
        _uiState.update { current ->
            current.copy(drill = target, drillBills = filterDrill(target))
        }
    }

    private suspend fun load() {
        val state = _uiState.value
        if (state.bookId <= 0L) return
        val (start, end) = state.bounds
        // v1.3.39：统计页一次进入要跑「区间聚合 + 原始流水 + 分类名 + 标签名」多组查询，
        // 旧实现串行 await，首屏要等全部排队完成。这里并行发起，总耗时取最长的一组。
        coroutineScope {
            val statsDeferred = async { getStatistics(state.bookId, start, end, state.granularity) }
            val billsDeferred = async { billRepository.findByTimeRange(state.bookId, start, end) }
            val expenseCategories = async {
                categoryRepository.observeByBook(state.bookId, CategoryKind.EXPENSE).first()
            }
            val incomeCategories = async {
                categoryRepository.observeByBook(state.bookId, CategoryKind.INCOME).first()
            }

            when (val result = statsDeferred.await()) {
                is Result.Success -> _uiState.update { it.copy(bundle = result.data) }
                is Result.Error -> _uiState.update { it.copy(message = result.error.userMessage) }
                Result.Loading -> Unit
            }
            val rawBills = billsDeferred.await().getOrDefault(emptyList())
            allBills = rawBills
            val bills = rawBills.filter { !it.isAdjustment && it.billType != BillType.TRANSFER }
            val expenseList = expenseCategories.await()
            val incomeList = incomeCategories.await()
            val categoryNames = (expenseList + incomeList).associate { it.categoryId to it.name }
            _uiState.update {
                it.copy(
                    bills = bills,
                    categoryNames = categoryNames,
                    expenseCategories = expenseList
                )
            }
        }
    }

    companion object {
        // v1.5.9：标签功能下线，第 7 个「标签统计」页签同步移除
        val TAB_TITLES = listOf("概览", "支出饼图", "收入饼图", "趋势图", "分类明细", "账户分析")
    }
}

private fun rangeBounds(range: StatsRange, customStart: Long, customEnd: Long): Pair<Long, Long> {
    val now = DateTimeUtils.nowMillis()
    return when (range) {
        StatsRange.TODAY -> DateTimeUtils.startOfDay(now) to DateTimeUtils.endOfDay(now)
        StatsRange.WEEK -> DateTimeUtils.startOfWeek(now) to DateTimeUtils.endOfDay(now)
        StatsRange.MONTH -> DateTimeUtils.startOfMonth(now) to DateTimeUtils.endOfMonth(now)
        StatsRange.YEAR -> {
            val year = DateTimeUtils.localDateTime(now).year
            val start = DateTimeUtils.parse("$year-01-01", "yyyy-MM-dd") ?: DateTimeUtils.startOfMonth(now)
            val end = DateTimeUtils.parse("$year-12-31", "yyyy-MM-dd") ?: DateTimeUtils.endOfMonth(now)
            start to DateTimeUtils.endOfDay(end)
        }
        StatsRange.CUSTOM -> customStart to customEnd
    }
}
