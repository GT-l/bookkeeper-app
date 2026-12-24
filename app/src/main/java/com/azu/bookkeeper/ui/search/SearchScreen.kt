package com.azu.bookkeeper.ui.search

import com.azu.bookkeeper.ui.common.CutePrimaryButton
import com.azu.bookkeeper.ui.common.AuroraDialog
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Checkbox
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
import com.azu.bookkeeper.ui.common.AppTopBar
import com.azu.bookkeeper.ui.common.AuroraSelectPill
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.CuteTextField
import com.azu.bookkeeper.domain.model.BillSource
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.ui.home.BillRow
import com.azu.bookkeeper.ui.navigation.Screen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    navController: NavController,
    viewModel: SearchViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showCategoryDialog by remember { mutableStateOf(false) }
    var categoryIdText by remember { mutableStateOf("") }

    Scaffold(topBar = { AppTopBar("搜索与筛选") }) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            CuteTextField(
                value = state.keyword,
                onValueChange = viewModel::setKeyword,
                label = "搜索",
                placeholder = "备注 / 分类 / 原文 / 标签",
                leadingEmoji = "🔍",
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)
            ) {
                AuroraSelectPill(
                    text = "全部类型",
                    selected = state.typeFilter == null,
                    onClick = { viewModel.setTypeFilter(null) }
                )
                BillType.entries.forEach { type ->
                    AuroraSelectPill(
                        text = type.label,
                        selected = state.typeFilter == type,
                        onClick = { viewModel.setTypeFilter(type) }
                    )
                }
            }
            Row(
                modifier = Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)
            ) {
                AuroraSelectPill(
                    text = "全部来源",
                    selected = state.sourceFilter == null,
                    onClick = { viewModel.setSourceFilter(null) }
                )
                listOf(BillSource.MANUAL, BillSource.IMPORT, BillSource.AUTO_CAPTURE, BillSource.QUICK_MANUAL)
                    .forEach { source ->
                        AuroraSelectPill(
                            text = source.label,
                            selected = state.sourceFilter == source,
                            onClick = { viewModel.setSourceFilter(source) }
                        )
                    }
            }
            Row(modifier = Modifier.padding(top = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                CuteOutlinedButton(onClick = { viewModel.selectAll() }) {
                    Text(if (state.selectedIds.size == state.results.size && state.results.isNotEmpty()) "取消全选" else "全选")
                }
                Text(
                    text = "共 ${state.results.size} 笔 · 已选 ${state.selectedIds.size}",
                    modifier = Modifier.padding(start = 12.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(modifier = Modifier.padding(top = 8.dp)) {
                CuteOutlinedButton(onClick = { showCategoryDialog = true }) { Text("批量改分类") }
                CuteOutlinedButton(
                    onClick = { viewModel.batchDelete() },
                    modifier = Modifier.padding(start = 6.dp)
                ) { Text("批量删除") }
            }
            state.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

            LazyColumn(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
                items(items = state.results, key = { it.billId }) { bill ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Checkbox(
                            checked = bill.billId in state.selectedIds,
                            onCheckedChange = { viewModel.toggleSelect(bill.billId) }
                        )
                        BillRow(
                            bill = bill,
                            onClick = { navController.navigate(Screen.billDetail(bill.billId)) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }

    if (showCategoryDialog) {
        AuroraDialog(
            onDismissRequest = { showCategoryDialog = false },
            title = { Text("批量修改分类") },
            text = {
                CuteTextField(
                    value = categoryIdText,
                    onValueChange = { categoryIdText = it },
                    label = "目标分类 ID（在分类管理页查看）",
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                CutePrimaryButton(onClick = {
                    categoryIdText.toLongOrNull()?.let { viewModel.batchSetCategory(it) }
                    showCategoryDialog = false
                }) { Text("确定", maxLines = 1, softWrap = false) }
            },
            dismissButton = {
                CuteOutlinedButton(onClick = { showCategoryDialog = false }) { Text("取消", maxLines = 1, softWrap = false) }
            }
        )
    }
}
