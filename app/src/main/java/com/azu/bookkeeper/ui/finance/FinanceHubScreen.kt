package com.azu.bookkeeper.ui.finance

import com.azu.bookkeeper.ui.common.SoftCard
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.AuroraSelectPill
import com.azu.bookkeeper.ui.common.AnimatedMoney
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.data.local.db.dao.RefundDao
import com.azu.bookkeeper.data.local.db.dao.ReimbursementDao
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.domain.usecase.bill.ObserveBillsUseCase
import com.azu.bookkeeper.domain.usecase.finance.BatchRegisterFinanceUseCase
import com.azu.bookkeeper.domain.usecase.finance.FinanceEntryFactory
import com.azu.bookkeeper.domain.usecase.finance.FinanceRegisterType
import com.azu.bookkeeper.ui.common.AppTopBar
import com.azu.bookkeeper.ui.common.CutePrimaryButton
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * v1.4.1：资金往来统一登记入口。
 *
 * 旧版四个往来子页各自让用户手工输入金额 / 事由，同一笔已入账的订单要重打一遍；
 * 本页直接取最近真实账单，勾选后批量登记，金额与商户均来自原订单，不猜不填。
 * 仅支持退款 / 报销——债务与分期会额外生成账单，从已有订单登记会双记（见 UseCase 注释）。
 */
@HiltViewModel
class FinanceHubViewModel @Inject constructor(
    private val observeBills: ObserveBillsUseCase,
    private val settings: SettingsRepository,
    private val register: BatchRegisterFinanceUseCase,
    private val refundDao: RefundDao,
    private val reimbursementDao: ReimbursementDao
) : ViewModel() {

    companion object {
        private const val RECENT_LIMIT = 30
    }

    data class UiState(
        val bills: List<Bill> = emptyList(),
        val selectedIds: Set<Long> = emptySet(),
        val type: FinanceRegisterType = FinanceRegisterType.REFUND,
        val registering: Boolean = false,
        val message: String? = null
    )

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val bookId = settings.defaultBookId.first()
            if (bookId <= 0L) return@launch
            // v1.5.2：已经登记过退款 / 报销的原订单不再出现在最近三十条里。
            // 三路 Flow 合并，登记成功后 DAO 流自动重发，列表立即刷新，不需要手动通知。
            combine(
                observeBills(bookId, RECENT_LIMIT),
                refundDao.observeByBook(bookId),
                reimbursementDao.observeByBook(bookId)
            ) { rows, refunds, reimbursements ->
                val registered = refunds.map { it.sourceBillId } +
                    reimbursements.map { it.sourceBillId }
                rows.filter { bill ->
                    bill.amountFen > 0L && !bill.isAdjustment &&
                        bill.billId !in registered
                }
            }
                .catch { emit(emptyList()) }
                .collect { visible ->
                    _state.update { it.copy(bills = visible) }
                }
        }
    }

    fun setType(type: FinanceRegisterType) {
        _state.update { it.copy(type = type) }
    }

    fun toggle(billId: Long) {
        _state.update {
            it.copy(
                selectedIds = if (billId in it.selectedIds) {
                    it.selectedIds - billId
                } else {
                    it.selectedIds + billId
                }
            )
        }
    }

    fun toggleAll() {
        _state.update {
            val allSelected = it.bills.isNotEmpty() && it.selectedIds.size == it.bills.size
            it.copy(selectedIds = if (allSelected) emptySet() else it.bills.map { bill -> bill.billId }.toSet())
        }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    fun registerSelected() {
        val current = _state.value
        if (current.registering || current.selectedIds.isEmpty()) return
        val chosen = current.bills.filter { it.billId in current.selectedIds }
        viewModelScope.launch {
            _state.update { it.copy(registering = true) }
            val result = register(chosen, current.type)
            val detail = if (result.failed > 0) {
                "，失败 ${result.failed} 笔：${result.messages.firstOrNull().orEmpty()}"
            } else {
                ""
            }
            _state.update {
                it.copy(
                    registering = false,
                    selectedIds = emptySet(),
                    message = "已登记 ${result.succeeded} 笔${detail}"
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinanceHubScreen(
    viewModel: FinanceHubViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()
    val allSelected = state.bills.isNotEmpty() && state.selectedIds.size == state.bills.size
    val selectedAmount = state.bills.filter { it.billId in state.selectedIds }.sumOf { it.amountFen }

    Scaffold(topBar = { AppTopBar("最近订单登记", subtitle = "勾选订单，一键登记退款 / 报销") }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                SoftCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "多选已入账订单，一键登记退款 / 报销。退款生成回款账单；报销只登记待到账，不重复记账。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column {
                                Text("已选笔数", style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${state.selectedIds.size} / ${state.bills.size}",
                                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("已选金额", style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                AnimatedMoney(
                                    fen = selectedAmount,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AuroraSelectPill(
                                text = "登记为退款",
                                selected = state.type == FinanceRegisterType.REFUND,
                                onClick = { viewModel.setType(FinanceRegisterType.REFUND) }
                            )
                            AuroraSelectPill(
                                text = "登记为报销",
                                selected = state.type == FinanceRegisterType.REIMBURSE,
                                onClick = { viewModel.setType(FinanceRegisterType.REIMBURSE) }
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CuteOutlinedButton(onClick = { viewModel.toggleAll() }) {
                                Text(if (allSelected) "取消全选" else "全选")
                            }
                            Text(
                                "共 ${state.bills.size} 笔可登记",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 12.dp)
                            )
                        }
                        CutePrimaryButton(
                            onClick = { viewModel.registerSelected() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (state.registering) "登记中…"
                                else "登记 ${state.selectedIds.size} 笔为${state.type.label}"
                            )
                        }
                        state.message?.let { message ->
                            Text(message, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            if (state.bills.isEmpty()) {
                item {
                    Text(
                        "当前账本还没有可登记的订单。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                    )
                }
            } else {
                items(state.bills, key = { it.billId }) { bill ->
                    SoftCard(
                        flat = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = bill.billId in state.selectedIds,
                                onCheckedChange = { viewModel.toggle(bill.billId) }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${FinanceEntryFactory.subject(bill)}  ${Money.format(bill.amountFen)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    DateTimeUtils.formatDateHeader(bill.billTime),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
