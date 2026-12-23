package com.azu.bookkeeper.ui.bill

import com.azu.bookkeeper.ui.common.AuroraLinearProgress
import com.azu.bookkeeper.ui.common.AnimatedMoney
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.azu.bookkeeper.ui.navigation.Screen
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.automation.learning.TextAnnotationPolicy
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.CycleType
import com.azu.bookkeeper.ui.common.AppTopBar
import com.azu.bookkeeper.ui.common.AuroraSelectPill
import com.azu.bookkeeper.ui.common.CuteAmountField
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.CutePrimaryButton
import com.azu.bookkeeper.ui.common.CuteTextField
import com.azu.bookkeeper.ui.common.SoftCard
import com.azu.bookkeeper.ui.widget.QuickCaptureWidget
import kotlinx.coroutines.launch

/** 记账 / 编辑表单；quickPrefill 已在 ViewModel 中回填。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BillEditScreen(
    navController: NavController,
    viewModel: BillEditViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var accountExpanded by remember { mutableStateOf(false) }
    var toAccountExpanded by remember { mutableStateOf(false) }
    var bookExpanded by remember { mutableStateOf(false) }
    var cycleExpanded by remember { mutableStateOf(false) }
    var timeText by remember(state.billTime) { mutableStateOf(DateTimeUtils.format(state.billTime)) }
    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) viewModel.addImage(uri.toString()) }

    // 任何离开路径都解除补记提醒抑制；不写库。
    DisposableEffect(Unit) {
        onDispose { viewModel.onCancel() }
    }

    /**
     * v1.3.5 修复「取消不了 / 返回黑屏」：
     * 识屏失败时表单可能被当作冷启动起始页（栈里只有它），此时 popBackStack() 返回 false，
     * 点取消毫无反应；再按系统返回就直接结束 Activity，用户看到桌面/黑屏。
     * 没有上一页时显式回首页并清空表单，保证「取消」永远有去处。
     */
    val exitForm: () -> Unit = {
        val popped = runCatching { navController.popBackStack() }.getOrDefault(false)
        if (!popped) {
            runCatching {
                navController.navigate(Screen.Home.route) {
                    popUpTo(Screen.BillEdit.route) { inclusive = true }
                    launchSingleTop = true
                }
            }
        }
    }

    // 幂等短路：来源事件已终态时不写库，直接提示并返回。
    LaunchedEffect(state.duplicateHandled) {
        if (state.duplicateHandled) {
            Toast.makeText(context, "该笔已补记，无需重复添加", Toast.LENGTH_SHORT).show()
            exitForm()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            com.azu.bookkeeper.ui.common.AppTopBar(
                if (state.billId > 0L) "编辑账单" else "记一笔"
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(16.dp)
        ) {
            // 类型（v1.7.0：极光选择胶囊，选中渐变底 + 弹一下）
            Row(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BillType.entries.forEach { type ->
                    AuroraSelectPill(
                        text = type.label,
                        selected = state.billType == type,
                        onClick = { viewModel.setBillType(type) }
                    )
                }
            }

            // 金额：整张卡片就是输入框，¥ 前缀 + 34sp 等宽数字 + 渐变聚焦描边
            CuteAmountField(
                value = state.amountText,
                onValueChange = viewModel::setAmount,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
            )

            // v1.5.2：识图结果改成两列网格全展示，不用一行一行横向划着找
            // v1.5.4：金额候选只显示纯数值（负数已去符号），点一下直接填入，不再判非法值
            if (state.amountCandidates.isNotEmpty()) {
                AnnotationLineGrid(
                    lines = state.amountCandidates,
                    savedLines = listOf(
                        TextAnnotationPolicy.amountDigits(state.savedAmountLine).orEmpty()
                    ),
                    title = "识别到的金额，点一下填入：",
                    onPick = viewModel::applyAmountCandidate
                )
            }

            // 账本
            CuteOutlinedButton(
                onClick = { bookExpanded = true },
                modifier = Modifier.padding(top = 12.dp)
            ) {
                Text("账本：${state.books.firstOrNull { it.bookId == state.bookId }?.name ?: "默认"}")
            }
            DropdownMenu(expanded = bookExpanded, onDismissRequest = { bookExpanded = false }) {
                state.books.forEach { book ->
                    DropdownMenuItem(
                        text = { Text(book.name) },
                        onClick = { viewModel.setBook(book.bookId); bookExpanded = false }
                    )
                }
            }

            // 分类：三列圆角胶囊网格，点击行为与原下拉选择完全一致
            Text(
                text = "分类",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 16.dp)
            )
            SoftCard(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (state.categories.isEmpty()) {
                        Text(
                            text = "暂无分类，请先在分类管理中添加",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    state.categories.chunked(3).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            row.forEach { category ->
                                AuroraSelectPill(
                                    text = if (category.parentId == 0L) category.name else "└ ${category.name}",
                                    selected = category.categoryId == state.categoryId,
                                    onClick = { viewModel.setCategory(category.categoryId) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            // v1.7.2：选中分类后的「本月同类累计」条（方案 E 补齐）
            if (state.categoryId > 0L && state.monthExpenseFen > 0L) {
                val catName = state.categories.firstOrNull { it.categoryId == state.categoryId }?.name.orEmpty()
                val share = (state.categoryMonthFen * 100f / state.monthExpenseFen).coerceIn(0f, 100f)
                SoftCard(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "$catName 本月累计",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            AnimatedMoney(
                                fen = state.categoryMonthFen,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        AuroraLinearProgress(
                            progress = (state.categoryMonthFen.toFloat() / state.monthExpenseFen.toFloat()).coerceIn(0f, 1f),
                            modifier = Modifier.fillMaxWidth(),
                            height = 6.dp
                        )
                        Text(
                            text = "占本月支出 ${"%.1f".format(share)}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 账户（转账时显示转入账户）
            CuteOutlinedButton(
                onClick = { accountExpanded = true },
                modifier = Modifier.padding(top = 12.dp)
            ) {
                Text("${if (state.billType == BillType.TRANSFER) "转出" else "账户"}：${state.accounts.firstOrNull { it.accountId == state.accountFrom }?.name ?: "未选择"}")
            }
            DropdownMenu(expanded = accountExpanded, onDismissRequest = { accountExpanded = false }) {
                state.accounts.forEach { account ->
                    DropdownMenuItem(
                        text = { Text("${account.name}（余额 ${com.azu.bookkeeper.core.Money.format(account.balanceFen)}）") },
                        onClick = { viewModel.setAccountFrom(account.accountId); accountExpanded = false }
                    )
                }
            }
            if (state.billType == BillType.TRANSFER) {
                CuteOutlinedButton(
                    onClick = { toAccountExpanded = true },
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Text("转入：${state.accounts.firstOrNull { it.accountId == state.accountTo }?.name ?: "未选择"}")
                }
                DropdownMenu(expanded = toAccountExpanded, onDismissRequest = { toAccountExpanded = false }) {
                    state.accounts.forEach { account ->
                        DropdownMenuItem(
                            text = { Text(account.name) },
                            onClick = { viewModel.setAccountTo(account.accountId); toAccountExpanded = false }
                        )
                    }
                }
            }

            // 时间（支持多格式文本解析）
            CuteTextField(
                value = timeText,
                onValueChange = { timeText = it },
                label = "时间",
                placeholder = "yyyy-MM-dd HH:mm",
                leadingEmoji = "🕒",
                supportingText = "支持 11-26 14:30 / 今天 14:30 等写法，点「应用时间」生效",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 20.dp)
            )
            Row(modifier = Modifier.padding(top = 4.dp)) {
                CuteOutlinedButton(onClick = { timeText = DateTimeUtils.format(DateTimeUtils.nowMillis()) }) {
                    Text("现在")
                }
                CuteOutlinedButton(
                    onClick = {
                        val parsed = DateTimeUtils.parseFlexible(timeText)
                        if (parsed != null) viewModel.setBillTime(parsed)
                        else Toast.makeText(context, "时间格式无法识别", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.padding(start = 8.dp)
                ) { Text("应用时间") }
            }

            // 图片（URI 字符串作为索引，真实加密落盘由 T4/相册选择器完善）
            Row(modifier = Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                CuteOutlinedButton(onClick = { imagePicker.launch("image/*") }) { Text("添加图片") }
                Text(
                    text = "已选 ${state.imagePaths.size}/9",
                    modifier = Modifier.padding(start = 12.dp)
                )
            }
            state.imagePaths.forEach { path ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = path.take(48), modifier = Modifier.weight(1f))
                    CuteOutlinedButton(onClick = { viewModel.removeImage(path) }) { Text("移除") }
                }
            }

            // 周期
            CuteOutlinedButton(
                onClick = { cycleExpanded = true },
                modifier = Modifier.padding(top = 12.dp)
            ) {
                Text("周期：${state.cycleType.label}")
            }
            Text(
                text = if (state.cycleType == CycleType.NONE) {
                    "不重复：只记这一笔"
                } else {
                    "按周期自动记账：以本笔日期为起点按本地日历逐期生成，不设截止日期；改回「不重复」即停止"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
            DropdownMenu(expanded = cycleExpanded, onDismissRequest = { cycleExpanded = false }) {
                CycleType.entries.forEach { type ->
                    DropdownMenuItem(
                        text = { Text(type.label) },
                        onClick = { viewModel.setCycle(type); cycleExpanded = false }
                    )
                }
            }

            CuteTextField(
                value = state.remark,
                onValueChange = viewModel::setRemark,
                label = "备注 / 商家",
                placeholder = "例如：瑞幸咖啡 · 生椰拿铁",
                leadingEmoji = "🏷️",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 20.dp)
            )

            // v1.5.3：备注处的识图结果支持多选——点几条拼几条，再点一次取消。
            if (state.annotationLines.isNotEmpty()) {
                AnnotationLineGrid(
                    lines = state.annotationLines,
                    savedLines = state.selectedRemarkLines,
                    title = "识别到的文字，可多选拼成备注（再点取消）：",
                    onPick = viewModel::toggleRemarkAnnotationLine
                )
                Text(
                    text = "当前备注由 ${state.selectedRemarkLines.size} 条识别文字组成；直接改上面的输入框会清空多选。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            state.error?.let { error ->
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }

            Row(modifier = Modifier.fillMaxWidth().padding(top = 20.dp)) {
                CuteOutlinedButton(
                    onClick = exitForm,
                    enabled = !state.isSaving,
                    modifier = Modifier.weight(1f)
                ) { Text("取消") }
                CutePrimaryButton(
                    onClick = {
                        DateTimeUtils.parseFlexible(timeText)?.let(viewModel::setBillTime)
                        viewModel.save { _ ->
                            Toast.makeText(context, "已保存", Toast.LENGTH_SHORT).show()
                            // v1.5.2：改完金额要立刻刷新当前扣款金额的展示——
                            // 常驻通知 + 桌面小组件都重取一次，不能等下次记账才更新。
                            scope.launch {
                                runCatching { QuickCaptureWidget.refresh(context) }
                                runCatching {
                                    com.azu.bookkeeper.automation.service.AutoCaptureForegroundService
                                        .refreshNow(context)
                                }
                            }
                            exitForm()
                        }
                    },
                    enabled = !state.isSaving,
                    modifier = Modifier.weight(1f).padding(start = 8.dp)
                ) { Text(if (state.isSaving) "保存中…" else "保存") }
            }
        }
    }
}

/**
 * v1.5.2：识图结果的两列网格。
 *
 * 旧版是 Row + horizontalScroll，每行都得横向划过去找，用户反馈「一个一个划太慢」。
 * 现在所有识别行一次铺开，点一下直接填入对应字段；已记住的行高亮。
 */
@Composable
private fun AnnotationLineGrid(
    lines: List<String>,
    savedLines: List<String>,
    title: String,
    onPick: (String) -> Unit
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
    )
    SoftCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            lines.chunked(2).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    row.forEach { line ->
                        FilterChip(
                            selected = line in savedLines,
                            onClick = { onPick(line) },
                            label = { Text(line, maxLines = 2) },
                            shape = MaterialTheme.shapes.small,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}
