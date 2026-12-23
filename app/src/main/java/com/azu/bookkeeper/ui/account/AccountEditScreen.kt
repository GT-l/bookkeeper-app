package com.azu.bookkeeper.ui.account

import com.azu.bookkeeper.ui.common.SoftCard
import com.azu.bookkeeper.ui.common.CuteTextField
import com.azu.bookkeeper.ui.common.CutePrimaryButton
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.AppTopBar
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.azu.bookkeeper.domain.model.AccountType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountEditScreen(
    navController: NavController,
    viewModel: AccountEditViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var typeExpanded by remember { mutableStateOf(false) }

    Scaffold(topBar = { AppTopBar(if (state.accountId > 0L) "编辑账户" else "新增账户", subtitle = "余额由账单自动汇总") }) { padding ->
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)
        ) {
            SoftCard(modifier = Modifier.fillMaxWidth()) {
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)
                ) {
                    CuteTextField(
                        value = state.name,
                        onValueChange = viewModel::setName,
                        label = "账户名称",
                        placeholder = "例如 招商银行储蓄卡",
                        leadingEmoji = "💳",
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    CuteOutlinedButton(onClick = { typeExpanded = true }) {
                        Text("类型：${state.type.label}")
                    }
                    DropdownMenu(expanded = typeExpanded, onDismissRequest = { typeExpanded = false }) {
                        AccountType.entries.forEach { type ->
                            DropdownMenuItem(
                                text = { Text(type.label + if (type == AccountType.CREDIT_CARD) "（负债）" else "") },
                                onClick = { viewModel.setType(type); typeExpanded = false }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    CuteTextField(
                        value = state.initialBalanceText,
                        onValueChange = viewModel::setInitialBalance,
                        label = "初始余额（元，信用卡欠款填负数）",
                        placeholder = "0.00",
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    CuteTextField(
                        value = state.icon,
                        onValueChange = viewModel::setIcon,
                        label = "图标（可选）",
                        placeholder = "💬 / 🏦 …",
                        leadingEmoji = "🏷️",
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    CuteTextField(
                        value = state.remark,
                        onValueChange = viewModel::setRemark,
                        label = "备注（可选）",
                        placeholder = "尾号 / 额度说明",
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        Checkbox(checked = state.enabled, onCheckedChange = viewModel::setEnabled)
                        Text("启用（停用后不可选，历史账单保留）")
                    }

                    if (state.type == AccountType.CREDIT_CARD) {
                        Text(
                            "账单日与还款日",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(top = 12.dp)
                        )
                        CuteTextField(
                            value = state.billDayText,
                            onValueChange = viewModel::setBillDay,
                            label = "账单日（1~28）",
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                            modifier = Modifier.fillMaxWidth()
                        )
                        CuteTextField(
                            value = state.dueDayText,
                            onValueChange = viewModel::setDueDay,
                            label = "还款日（1~28）",
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                            Checkbox(checked = state.reminderEnabled, onCheckedChange = viewModel::setReminderEnabled)
                            Text("临近还款日时提醒我")
                        }
                    }
                    state.message?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
            CutePrimaryButton(
                onClick = { viewModel.save { navController.popBackStack() } },
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp)
            ) { Text("保存") }
        }
    }
}
