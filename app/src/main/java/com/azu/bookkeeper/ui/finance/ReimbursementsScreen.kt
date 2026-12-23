package com.azu.bookkeeper.ui.finance

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import com.azu.bookkeeper.ui.common.AuroraSelectPill
import com.azu.bookkeeper.ui.common.AnimatedMoney
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.data.local.db.dao.ReimbursementDao
import com.azu.bookkeeper.data.mapper.toDomain
import com.azu.bookkeeper.domain.model.CategoryKind
import com.azu.bookkeeper.domain.model.ReimburseStatus
import com.azu.bookkeeper.domain.model.Reimbursement
import com.azu.bookkeeper.domain.repository.BillRepository
import com.azu.bookkeeper.domain.repository.CategoryRepository
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.domain.usecase.finance.AddReimbursementUseCase
import com.azu.bookkeeper.domain.usecase.finance.ReceiveReimbursementUseCase
import com.azu.bookkeeper.domain.usecase.finance.ReimburseQuickSelectPolicy
import com.azu.bookkeeper.domain.usecase.finance.ReimburseTimeRange
import com.azu.bookkeeper.domain.usecase.finance.UpdateReimbursementUseCase
import com.azu.bookkeeper.ui.common.AppTopBar
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.CutePrimaryButton
import com.azu.bookkeeper.ui.common.CuteTextField
import com.azu.bookkeeper.ui.common.EmptyState
import com.azu.bookkeeper.ui.common.SoftCard
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ReimbursementsViewModel @Inject constructor(
    private val dao: ReimbursementDao,
    private val settings: SettingsRepository,
    private val add: AddReimbursementUseCase,
    private val receive: ReceiveReimbursementUseCase,
    private val update: UpdateReimbursementUseCase,
    private val billRepository: BillRepository,
    private val categoryRepository: CategoryRepository
) : ViewModel() {
    data class UiState(
        val items: List<Reimbursement> = emptyList(),
        val title: String = "",
        val amountText: String = "",
        val filter: Int = -1,
        /** 报销单 id → 用途（关联账单的分类名；手工报销单用事由兜底）。 */
        val purposeNames: Map<Long, String> = emptyMap(),
        /** 报销单 id → 用于时间段筛选的时间（关联账单的消费时间，否则创建时间）。 */
        val timeOverrides: Map<Long, Long> = emptyMap(),
        val selectedIds: Set<Long> = emptySet(),
        val timeRange: ReimburseTimeRange = ReimburseTimeRange.ALL,
        val purposeFilter: String? = null,
        val busy: Boolean = false,
        val message: String? = null
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val bookId = settings.defaultBookId.first()
            if (bookId > 0L) {
                combine(
                    dao.observeByBook(bookId),
                    categoryRepository.observeByBook(bookId, CategoryKind.EXPENSE),
                    categoryRepository.observeByBook(bookId, CategoryKind.INCOME)
                ) { rows, expense, income -> Triple(rows, expense, income) }
                    .collect { (rows, expense, income) ->
                        val categoryNames = (expense + income).associate { it.categoryId to it.name }
                        val purposes = mutableMapOf<Long, String>()
                        val times = mutableMapOf<Long, Long>()
                        rows.forEach { entity ->
                            val linked = if (entity.sourceBillId > 0L) {
                                billRepository.getBill(entity.sourceBillId).getOrNull()
                            } else null
                            purposes[entity.reimbursementId] = when {
                                linked != null -> categoryNames[linked.categoryId] ?: "未分类"
                                else -> entity.title.trim().ifEmpty { "未填写事由" }
                            }
                            times[entity.reimbursementId] =
                                linked?.billTime?.takeIf { it > 0L } ?: entity.createAt
                        }
                        val ids = rows.map { it.reimbursementId }.toSet()
                        _uiState.update { current ->
                            current.copy(
                                items = rows.map { e -> e.toDomain() },
                                purposeNames = purposes,
                                timeOverrides = times,
                                selectedIds = current.selectedIds.intersect(ids)
                            )
                        }
                    }
            }
        }
    }

    fun setTitle(v: String) = _uiState.update { it.copy(title = v) }
    fun setAmount(v: String) = _uiState.update { it.copy(amountText = v) }
    fun setFilter(v: Int) = _uiState.update { it.copy(filter = v, selectedIds = emptySet()) }
    fun consumeMessage() = _uiState.update { it.copy(message = null) }

    fun submit() {
        val s = _uiState.value
        val amount = Money.parse(s.amountText)
        if (amount == null || amount <= 0L) {
            _uiState.update { it.copy(message = "请输入有效金额") }
            return
        }
        viewModelScope.launch {
            val bookId = settings.defaultBookId.first()
            val result = add(Reimbursement(bookId = bookId, title = s.title, amountFen = amount))
            _uiState.update {
                it.copy(
                    message = if (result is Result.Success) "已加入报销清单" else
                        (result as? Result.Error)?.error?.userMessage ?: "保存失败",
                    title = "", amountText = ""
                )
            }
        }
    }

    fun markSubmitted(id: Long) = viewModelScope.launch {
        val r = update.setStatus(id, ReimburseStatus.SUBMITTED)
        _uiState.update { it.copy(message = if (r.isSuccess) "已标记为待到账" else "操作失败") }
    }

    fun markReceived(id: Long) = viewModelScope.launch {
        val r = receive(id, 0L)
        _uiState.update {
            it.copy(message = if (r.isSuccess) "报销已到账，收入账单已生成" else
                (r as? Result.Error)?.error?.userMessage ?: "操作失败")
        }
    }

    fun reject(id: Long) = viewModelScope.launch {
        val r = update.setStatus(id, ReimburseStatus.REJECTED)
        _uiState.update { it.copy(message = if (r.isSuccess) "已标记为驳回" else "操作失败") }
    }

    fun delete(id: Long) = viewModelScope.launch {
        val r = update.deleteRecord(id)
        _uiState.update { it.copy(message = if (r.isSuccess) "已删除报销单" else "删除失败") }
    }

    // ---------- v1.5.5：报销单列表快速选择 + 批量操作 ----------

    private fun candidates(): List<ReimburseQuickSelectPolicy.Candidate> {
        val s = _uiState.value
        return s.items.map { item ->
            ReimburseQuickSelectPolicy.Candidate(
                id = item.reimbursementId,
                statusCode = item.status.code,
                timeMillis = s.timeOverrides[item.reimbursementId] ?: item.createAt,
                purpose = s.purposeNames[item.reimbursementId].orEmpty()
            )
        }
    }

    private fun applyCriteriaSelection() {
        val s = _uiState.value
        val selected = ReimburseQuickSelectPolicy.select(
            candidates = candidates(),
            statusFilter = s.filter,
            timeRange = s.timeRange,
            purpose = s.purposeFilter
        )
        _uiState.update { it.copy(selectedIds = selected) }
    }

    fun setTimeRange(range: ReimburseTimeRange) {
        _uiState.update { it.copy(timeRange = range) }
        applyCriteriaSelection()
    }

    fun setPurposeFilter(purpose: String?) {
        _uiState.update { it.copy(purposeFilter = purpose) }
        applyCriteriaSelection()
    }

    fun clearQuickSelection() {
        _uiState.update {
            it.copy(
                timeRange = ReimburseTimeRange.ALL,
                purposeFilter = null,
                selectedIds = emptySet()
            )
        }
    }

    fun toggleSelect(id: Long) {
        _uiState.update { current ->
            val selected = current.selectedIds
            current.copy(selectedIds = if (id in selected) selected - id else selected + id)
        }
    }

    fun toggleAllShown(shownIds: List<Long>) {
        _uiState.update { current ->
            val allSelected = shownIds.isNotEmpty() && shownIds.all { it in current.selectedIds }
            current.copy(selectedIds = if (allSelected) emptySet() else shownIds.toSet())
        }
    }

    private fun batchUpdate(
        verb: String,
        eligible: (Reimbursement) -> Boolean,
        action: suspend (Reimbursement) -> Boolean
    ) {
        val s = _uiState.value
        if (s.busy) return
        val selected = s.items.filter { it.reimbursementId in s.selectedIds }
        if (selected.isEmpty()) {
            _uiState.update { it.copy(message = "请先勾选报销单") }
            return
        }
        val targets = selected.filter(eligible)
        if (targets.isEmpty()) {
            _uiState.update { it.copy(message = "选中的报销单没有可${verb}的") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true) }
            var ok = 0
            targets.forEach { item -> if (action(item)) ok++ }
            val skipped = selected.size - targets.size
            val detail = if (skipped > 0) "（跳过 $skipped 笔状态不适用）" else ""
            _uiState.update {
                it.copy(
                    busy = false,
                    selectedIds = emptySet(),
                    timeRange = ReimburseTimeRange.ALL,
                    purposeFilter = null,
                    message = "已${verb} $ok 笔$detail"
                )
            }
        }
    }

    fun batchSubmit() = batchUpdate(
        verb = "标记为已提交",
        eligible = { it.status == ReimburseStatus.PENDING },
        action = { update.setStatus(it.reimbursementId, ReimburseStatus.SUBMITTED).isSuccess }
    )

    fun batchReceive() = batchUpdate(
        verb = "标记为已到账",
        eligible = { it.status == ReimburseStatus.PENDING || it.status == ReimburseStatus.SUBMITTED },
        action = { receive(it.reimbursementId, 0L).isSuccess }
    )

    fun batchReject() = batchUpdate(
        verb = "标记为驳回",
        eligible = { it.status == ReimburseStatus.PENDING || it.status == ReimburseStatus.SUBMITTED },
        action = { update.setStatus(it.reimbursementId, ReimburseStatus.REJECTED).isSuccess }
    )

    fun batchDelete() = batchUpdate(
        verb = "删除",
        eligible = { it.status == ReimburseStatus.REJECTED },
        action = { update.deleteRecord(it.reimbursementId).isSuccess }
    )
}

@Composable
fun ReimbursementsScreen(vm: ReimbursementsViewModel = hiltViewModel()) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val shown = remember(state.items, state.filter) {
        if (state.filter < 0) state.items else state.items.filter { it.status.code == state.filter }
    }
    val purposeChoices = remember(state.purposeNames, state.items) {
        state.items.mapNotNull { state.purposeNames[it.reimbursementId] }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
    }
    val allShownSelected = shown.isNotEmpty() && shown.all { it.reimbursementId in state.selectedIds }

    Scaffold(topBar = { AppTopBar("报销管理", subtitle = "垫付的钱，记得收回来") }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                val pendingSum = state.items.filter { it.status == ReimburseStatus.PENDING }.sumOf { it.amountFen }
                val submittedSum = state.items.filter { it.status == ReimburseStatus.SUBMITTED }.sumOf { it.amountFen }
                val receivedSum = state.items.filter { it.status == ReimburseStatus.RECEIVED }.sumOf { it.amountFen }
                SoftCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        listOf(
                            "待提交" to pendingSum,
                            "待到账" to submittedSum,
                            "已到账" to receivedSum
                        ).forEach { (label, fen) ->
                            Column(horizontalAlignment = Alignment.Start) {
                                Text(label, style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                AnimatedMoney(
                                    fen = fen,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (label == "已到账") MaterialTheme.colorScheme.tertiary
                                    else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
            item {
                SoftCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CuteTextField(value = state.title, onValueChange = vm::setTitle,
                            label = "报销事由", placeholder = "例如：出差高铁票", modifier = Modifier.fillMaxWidth())
                        CuteTextField(value = state.amountText, onValueChange = vm::setAmount,
                            label = "报销金额", placeholder = "例如 553.00",
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                            modifier = Modifier.fillMaxWidth())
                        CutePrimaryButton(onClick = vm::submit, modifier = Modifier.fillMaxWidth()) { Text("添加报销单") }
                        state.message?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall,
                                color = if (it.contains("失败")) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(-1 to "全部", 0 to "待提交", 1 to "待到账", 2 to "已到账", 3 to "已驳回").forEach { (code, label) ->
                        AuroraSelectPill(
                            text = label,
                            selected = state.filter == code,
                            onClick = { vm.setFilter(code) }
                        )
                    }
                }
            }

            // v1.5.5：快速操作——按整时间段 / 整用途圈选，再批量改状态或删除
            item {
                SoftCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("快速操作", fontWeight = FontWeight.SemiBold)
                                Text(
                                    "已选 ${state.selectedIds.size} / ${shown.size} 笔，可按整时间段、整用途快速圈选",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { vm.toggleAllShown(shown.map { it.reimbursementId }) }) {
                                Text(if (allShownSelected) "取消全选" else "全选")
                            }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(ReimburseTimeRange.entries.toList(), key = { it.name }) { range ->
                                AuroraSelectPill(
                                    text = "整${range.label}时间",
                                    selected = state.timeRange == range,
                                    onClick = { vm.setTimeRange(range) }
                                )
                            }
                            item {
                                TextButton(onClick = vm::clearQuickSelection) { Text("清除圈选") }
                            }
                        }
                        if (purposeChoices.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(purposeChoices, key = { it }) { purpose ->
                                    AuroraSelectPill(
                                        text = "用途·$purpose",
                                        selected = state.purposeFilter == purpose,
                                        onClick = {
                                            vm.setPurposeFilter(if (state.purposeFilter == purpose) null else purpose)
                                        }
                                    )
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            TextButton(
                                onClick = vm::batchSubmit,
                                enabled = state.selectedIds.isNotEmpty() && !state.busy
                            ) { Text("标记已提交") }
                            TextButton(
                                onClick = vm::batchReceive,
                                enabled = state.selectedIds.isNotEmpty() && !state.busy
                            ) { Text("标记已到账") }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = vm::batchReject,
                                enabled = state.selectedIds.isNotEmpty() && !state.busy
                            ) { Text("驳回") }
                            CuteOutlinedButton(
                                onClick = vm::batchDelete,
                                enabled = state.selectedIds.isNotEmpty() && !state.busy
                            ) { Text("删除") }
                        }
                    }
                }
            }

            if (shown.isEmpty()) {
                item { EmptyState("这个筛选下还没有报销单") }
            } else {
                items(shown, key = { it.reimbursementId }) { item ->
                    val purpose = state.purposeNames[item.reimbursementId].orEmpty()
                    val shownTime = state.timeOverrides[item.reimbursementId] ?: item.createAt
                    Row(
                        Modifier.fillMaxWidth().padding(start = 8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Checkbox(
                            checked = item.reimbursementId in state.selectedIds,
                            onCheckedChange = { vm.toggleSelect(item.reimbursementId) }
                        )
                        SoftCard(modifier = Modifier.weight(1f).padding(end = 16.dp, top = 2.dp, bottom = 2.dp)) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(item.title, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "${item.status.label} · ${DateTimeUtils.format(shownTime, "MM-dd")}" +
                                                if (purpose.isNotBlank()) " · 用途 $purpose" else "",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    AnimatedMoney(
                                        fen = item.amountFen,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (item.status == ReimburseStatus.PENDING) {
                                        TextButton(onClick = { vm.markSubmitted(item.reimbursementId) }) { Text("已提交") }
                                    }
                                    if (item.status == ReimburseStatus.PENDING || item.status == ReimburseStatus.SUBMITTED) {
                                        TextButton(onClick = { vm.markReceived(item.reimbursementId) }) { Text("已到账") }
                                        TextButton(onClick = { vm.reject(item.reimbursementId) }) { Text("驳回") }
                                    }
                                    if (item.status == ReimburseStatus.REJECTED) {
                                        CuteOutlinedButton(onClick = { vm.delete(item.reimbursementId) }) { Text("删除") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
