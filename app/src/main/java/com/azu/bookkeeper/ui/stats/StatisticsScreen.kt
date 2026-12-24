package com.azu.bookkeeper.ui.stats

import com.azu.bookkeeper.ui.common.AuroraDialog
import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.usecase.stats.StatsGranularity
import com.azu.bookkeeper.ui.common.AppTopBar
import com.azu.bookkeeper.ui.common.AuroraLinearProgress
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.CutePrimaryButton
import com.azu.bookkeeper.ui.common.CuteTextField
import com.azu.bookkeeper.ui.common.EmptyState
import com.azu.bookkeeper.ui.common.SoftCard
import com.azu.bookkeeper.ui.home.BillRow
import com.azu.bookkeeper.ui.navigation.Screen
import com.azu.bookkeeper.ui.stats.component.ChartPalette
import com.azu.bookkeeper.ui.stats.component.PieChartView
import com.azu.bookkeeper.ui.stats.component.StatsSummaryCards
import com.azu.bookkeeper.ui.stats.component.TrendChartView
import com.azu.bookkeeper.ui.stats.component.TrendMode
import com.azu.bookkeeper.ui.theme.DarkBackground
import com.azu.bookkeeper.ui.theme.ExpenseRed
import com.azu.bookkeeper.ui.theme.IncomeGreen
import com.azu.bookkeeper.ui.theme.LightBackground

/**
 * 统计报表。
 *
 * 这一版的主题是「和全站对齐」：顶栏用 [AppTopBar]，时间范围与页签都改成胶囊，
 * 图表全部装进 [SoftCard] 并配标题/说明，明细列表用「名次 + 金额 + 占比条」的卡片行，
 * 不再是裸 Row + Divider 拼出来的表格感。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatisticsScreen(
    navController: NavController,
    viewModel: StatisticsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val drill = state.drill

    // v1.3.38 起底栏不再保存 / 还原状态，进入统计页即重建实例；这里再主动刷一次，
    // 保证换账本 / 新增账单后回到这里看到的是新数据。
    LaunchedEffect(Unit) { viewModel.refresh() }

    // 截图成功 / 加载失败的提示自动消失，别一直压在页面上
    LaunchedEffect(state.message) {
        if (state.message != null) {
            kotlinx.coroutines.delay(3_000L)
            viewModel.dismissMessage()
        }
    }

    // 下钻：独立的整页，不再在统计页顶上硬塞一行「返回统计」
    if (drill != null) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                AppTopBar(
                    title = "明细",
                    subtitle = drill.title,
                    actions = {
                        TextButton(onClick = { viewModel.closeDrill() }) {
                            Text("返回统计", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                )
            }
        ) { padding ->
            if (state.isOtherExpenseDrill) {
                Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                    OtherExpenseDrillList(state = state, viewModel = viewModel, navController = navController)
                }
            } else if (state.drillBills.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                    EmptyState("该条件下没有账单")
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(items = state.drillBills, key = { it.billId }) { bill ->
                        BillRow(
                            bill = bill,
                            onClick = { navController.navigate(Screen.billDetail(bill.billId)) }
                        )
                    }
                }
            }
        }
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = "统计",
                subtitle = listOf(
                    state.bookName.ifBlank { "当前账本" },
                    state.range.label
                ).joinToString(" · "),
                actions = {
                    // 日历 / 热力 / 同比环比入口：独立页面，不占 7 个页签
                    TextButton(onClick = { navController.navigate(Screen.CalendarStats.route) }) {
                        Text("日历", style = MaterialTheme.typography.labelMedium)
                    }
                    // 截图目前由 MPAndroidChart 组件完成；纯列表页没有可截的图表，
                    // 与其点完毫无反应，不如只在 1/2/3 三个图表页显示按钮。
                    if (state.tab in 1..3) {
                        TextButton(onClick = { viewModel.requestScreenshot() }) {
                            Text(text = "📷", fontSize = 16.sp)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // 时间范围：横向滚动的胶囊，选中填充主色
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(items = StatsRange.ALL, key = { it.name }) { range ->
                    StatPill(
                        label = range.label,
                        selected = state.range == range,
                        onClick = {
                            if (range == StatsRange.CUSTOM) {
                                // v1.5.9：点「自定义」不再直接套当前区间（点了像没反应），
                                // 改为弹出开始 / 结束日期选择对话框。
                                viewModel.openCustomRangePicker()
                            } else {
                                viewModel.setRange(range)
                            }
                        }
                    )
                }
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(items = StatisticsViewModel.TAB_TITLES.withIndex().toList(), key = { it.index }) { entry ->
                    StatPill(
                        label = entry.value,
                        selected = state.tab == entry.index,
                        style = PillStyle.SOFT,
                        onClick = { viewModel.setTab(entry.index) }
                    )
                }
            }

            Box(modifier = Modifier.fillMaxSize().weight(1f)) {
                when (state.tab) {
                    0 -> OverviewTab(state, viewModel)
                    1 -> CategoryPieTab(
                        title = "支出构成",
                        subtitle = "点扇区或排行行可下钻到对应分类",
                        totalLabel = "总支出",
                        slices = state.bundle.expenseByCategory.map { item ->
                            (state.categoryNames[item.categoryId] ?: "未分类") to item.amountFen / 100f
                        },
                        items = state.bundle.expenseByCategory,
                        names = state.categoryNames,
                        emptyText = "当前范围没有支出数据",
                        accent = ExpenseRed,
                        captureRequest = state.captureRequest,
                        onCaptured = viewModel::saveScreenshot,
                        onCaptureFailed = viewModel::screenshotFailed,
                        onSliceClick = { index ->
                            state.bundle.expenseByCategory.getOrNull(index)?.let { item ->
                                viewModel.drillCategory(item.categoryId, BillType.EXPENSE)
                            }
                            Unit
                        },
                        onRowClick = { categoryId ->
                            viewModel.drillCategory(categoryId, BillType.EXPENSE)
                        }
                    )

                    2 -> CategoryPieTab(
                        title = "收入构成",
                        subtitle = "点扇区或排行行可下钻到对应分类",
                        totalLabel = "总收入",
                        slices = state.bundle.incomeByCategory.map { item ->
                            (state.categoryNames[item.categoryId] ?: "未分类") to item.amountFen / 100f
                        },
                        items = state.bundle.incomeByCategory,
                        names = state.categoryNames,
                        emptyText = "当前范围没有收入数据",
                        accent = IncomeGreen,
                        captureRequest = state.captureRequest,
                        onCaptured = viewModel::saveScreenshot,
                        onCaptureFailed = viewModel::screenshotFailed,
                        onSliceClick = { index ->
                            state.bundle.incomeByCategory.getOrNull(index)?.let { item ->
                                viewModel.drillCategory(item.categoryId, BillType.INCOME)
                            }
                            Unit
                        },
                        onRowClick = { categoryId ->
                            viewModel.drillCategory(categoryId, BillType.INCOME)
                        }
                    )

                    3 -> TrendTab(state, viewModel)
                    4 -> CategoryTable(state, viewModel)
                    5 -> AccountTable(state, viewModel)
                }

                state.message?.let { message ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }
    }

    if (state.showCustomRangePicker) {
        CustomRangeDialog(
            initialStartMillis = state.customStart,
            initialEndMillis = state.customEnd,
            onDismiss = viewModel::dismissCustomRangePicker,
            onConfirm = { start, end -> viewModel.setCustomRange(start, end) }
        )
    }
}

/**
 * v1.5.9：统计页「自定义」时间范围对话框。
 * 两个日期都可以直接输入 yyyy-MM-dd，也可以点「选择」用系统日历挑；
 * 确定时校验格式与先后顺序，再按区间重新统计。
 */
@Composable
private fun CustomRangeDialog(
    initialStartMillis: Long,
    initialEndMillis: Long,
    onDismiss: () -> Unit,
    onConfirm: (Long, Long) -> Unit
) {
    val context = LocalContext.current
    var startText by remember { mutableStateOf(DateTimeUtils.format(initialStartMillis, "yyyy-MM-dd")) }
    var endText by remember { mutableStateOf(DateTimeUtils.format(initialEndMillis, "yyyy-MM-dd")) }
    var error by remember { mutableStateOf<String?>(null) }

    fun pickDate(currentText: String, onPicked: (String) -> Unit) {
        val initial = DateTimeUtils.parse(currentText.trim(), "yyyy-MM-dd") ?: DateTimeUtils.nowMillis()
        val dateTime = DateTimeUtils.localDateTime(initial)
        DatePickerDialog(
            context,
            { _, year, month, dayOfMonth ->
                val calendar = java.util.Calendar.getInstance().apply {
                    set(year, month, dayOfMonth, 0, 0, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                }
                onPicked(DateTimeUtils.format(calendar.timeInMillis, "yyyy-MM-dd"))
                error = null
            },
            dateTime.year,
            dateTime.monthValue - 1,
            dateTime.dayOfMonth
        ).show()
    }

    AuroraDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义时间范围") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "直接输入日期（yyyy-MM-dd），或点「选择」从日历里挑。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CuteTextField(
                        value = startText,
                        onValueChange = { startText = it; error = null },
                        label = "开始日期",
                        placeholder = "2026-12-01",
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { pickDate(startText) { startText = it } }) { Text("选择") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CuteTextField(
                        value = endText,
                        onValueChange = { endText = it; error = null },
                        label = "结束日期",
                        placeholder = "2026-12-20",
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { pickDate(endText) { endText = it } }) { Text("选择") }
                }
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            CutePrimaryButton(onClick = {
                val start = DateTimeUtils.parse(startText.trim(), "yyyy-MM-dd")
                val end = DateTimeUtils.parse(endText.trim(), "yyyy-MM-dd")
                when {
                    start == null || end == null ->
                        error = "日期格式应为 yyyy-MM-dd，例如 2026-12-01"
                    start > end -> error = "开始日期不能晚于结束日期"
                    else -> onConfirm(start, end)
                }
            }) { Text("确定", maxLines = 1, softWrap = false) }
        },
        dismissButton = { CuteOutlinedButton(onClick = onDismiss) { Text("取消", maxLines = 1, softWrap = false) } }
    )
}

/**
 * v1.5.5：其他支出（未识别用途）明细页。
 * 顶部「自动分类」用当前学到的页面标注 / 历史同类 / 关键词规则 / 分类名重新识别，
 * 结果逐条可取消，确认后应用并记住标注；下方剩余账单可多选后批量加到同一个用途，
 * 支持现场新建本账本还没有的用途（分类）。
 */
@Composable
private fun OtherExpenseDrillList(
    state: StatisticsViewModel.UiState,
    viewModel: StatisticsViewModel,
    navController: NavController
) {
    val r = state.reclassify
    val remaining = state.remainingBills
    val selectedRemaining = remaining.filter { it.billId in r.selectedIds }
    val acceptedCount = r.suggestions.count { it.accepted }
    val allRemainingSelected = remaining.isNotEmpty() && remaining.all { it.billId in r.selectedIds }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)
    ) {
        item {
            SoftCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "这些账单还没识别出用途。先用已学的页面标注、历史同类和规则自动判断，确认后应用；不对的可以单条取消。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CutePrimaryButton(
                            onClick = viewModel::runAutoClassify,
                            enabled = !r.running && !r.busy && state.drillBills.isNotEmpty()
                        ) {
                            Text(
                                when {
                                    r.running -> "识别中…"
                                    r.ran -> "重新自动分类"
                                    else -> "自动分类"
                                }
                            )
                        }
                        Text(
                            "${state.drillBills.size} 笔其他支出",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    r.message?.let { message ->
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (r.suggestions.isNotEmpty()) {
                        Text(
                            "识别结果（取消勾选 = 不采纳这条）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        if (r.suggestions.isNotEmpty()) {
            items(items = r.suggestions, key = { "sg-${it.billId}" }) { item ->
                SoftCard(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    flat = true
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = item.accepted,
                            onCheckedChange = { viewModel.toggleSuggestion(item.billId) }
                        )
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text(
                                item.remark.ifBlank { "未填写备注" },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "${Money.format(item.amountFen)} · ${DateTimeUtils.format(item.billTime, "MM-dd HH:mm")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "识别为「${item.categoryName}」 · ${item.reason}" + if (item.accepted) "" else " · 已取消",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (item.accepted) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CutePrimaryButton(
                        onClick = viewModel::applyAcceptedSuggestions,
                        enabled = acceptedCount > 0 && !r.busy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (r.busy) "处理中…" else "应用已确认的 $acceptedCount 笔")
                    }
                    CuteOutlinedButton(
                        onClick = viewModel::cancelAllSuggestions,
                        enabled = !r.busy && r.suggestions.any { it.accepted }
                    ) {
                        Text("全部取消")
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "待归类 ${remaining.size} 笔",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (remaining.isNotEmpty()) {
                    CuteOutlinedButton(onClick = viewModel::toggleSelectAllRemaining) {
                        Text(if (allRemainingSelected) "取消全选" else "全选")
                    }
                }
            }
        }

        if (remaining.isNotEmpty()) {
            item {
                CutePrimaryButton(
                    onClick = viewModel::openPurposePicker,
                    enabled = selectedRemaining.isNotEmpty() && !r.busy,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Text(
                        if (selectedRemaining.isEmpty()) "添加到同一用途"
                        else "添加到同一用途（已选 ${selectedRemaining.size} 笔）"
                    )
                }
            }
            items(items = remaining, key = { "rm-${it.billId}" }) { bill ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = bill.billId in r.selectedIds,
                        onCheckedChange = { viewModel.toggleRemainingBill(bill.billId) }
                    )
                    BillRow(
                        bill = bill,
                        onClick = { navController.navigate(Screen.billDetail(bill.billId)) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        } else if (state.drillBills.isEmpty()) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "该条件下没有账单",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else if (r.suggestions.isEmpty() && r.ran && !r.running) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "这些账单已全部处理完",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (r.showPurposePicker) {
        PurposePickerDialog(state = state, viewModel = viewModel)
    }
}

@Composable
private fun PurposePickerDialog(
    state: StatisticsViewModel.UiState,
    viewModel: StatisticsViewModel
) {
    var showCreate by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    val currentId = state.drill?.categoryId ?: -1L
    val choices = state.expenseCategories.filter { it.categoryId != currentId }

    if (showCreate) {
        AuroraDialog(
            onDismissRequest = { showCreate = false },
            title = { Text("新建用途分类") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "软件里还没有这个用途。新建后会把勾选的 ${state.reclassify.selectedIds.size} 笔都归到它，并记住这次标注。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    CuteTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = "用途名称",
                        placeholder = "例如：咖啡、宠物、打车",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                CutePrimaryButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val name = newName.trim()
                        showCreate = false
                        newName = ""
                        viewModel.createAndApplyPurpose(name)
                    }
                ) { Text("新建并归类", maxLines = 1, softWrap = false) }
            },
            dismissButton = {
                CuteOutlinedButton(onClick = { showCreate = false }) { Text("返回", maxLines = 1, softWrap = false) }
            }
        )
    } else {
        AuroraDialog(
            onDismissRequest = viewModel::dismissPurposePicker,
            title = { Text("添加到同一用途") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CuteOutlinedButton(
                        onClick = { showCreate = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("＋ 新建用途") }
                    choices.forEach { category ->
                        TextButton(
                            onClick = { viewModel.applyBatchPurpose(category.categoryId, category.name) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(category.name) }
                    }
                    if (choices.isEmpty()) {
                        Text(
                            "还没有可用的支出分类，点上面新建一个。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                CutePrimaryButton(onClick = viewModel::dismissPurposePicker) { Text("取消", maxLines = 1, softWrap = false) }
            }
        )
    }
}

/** 统一的胶囊筛选：PRIMARY 用于时间范围，SOFT 用于页签（选中浅底 + 主色字）。 */
private enum class PillStyle { PRIMARY, SOFT }

@Composable
private fun StatPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    style: PillStyle = PillStyle.PRIMARY
) {
    val background = when {
        selected && style == PillStyle.PRIMARY -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surface
    }
    val content = when {
        selected && style == PillStyle.PRIMARY -> MaterialTheme.colorScheme.onPrimary
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = CircleShape,
        color = background,
        contentColor = content,
        modifier = Modifier.clip(CircleShape).clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
        )
    }
}

/** 概览：统计摘要卡（净结余主卡 + 预算完成度）。 */
@Composable
private fun OverviewTab(state: StatisticsViewModel.UiState, viewModel: StatisticsViewModel) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            StatsSummaryCards(
                summary = state.bundle.summary,
                onIncomeClick = { viewModel.drillType(BillType.INCOME) },
                onExpenseClick = { viewModel.drillType(BillType.EXPENSE) }
            )
        }
    }
}

/**
 * 收支环形图页：环形图卡（圆心总额 + 最大项）+ 分类排行卡。
 *
 * v1.6.0：针对「太丑、信息不直观」重做——
 * - 圆心直接给出总额 / 笔数，不用心算；
 * - 排行行色点、占比条与环形图扇区使用同一套颜色（[ChartPalette.colorAt]）；
 * - 排行行补齐「金额 + 百分比 + 笔数」三件套，一眼看出钱花在哪；
 * - 保留整块（图 + 排行 + 页面底色）截图与点击下钻。
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun CategoryPieTab(
    title: String,
    subtitle: String,
    totalLabel: String,
    slices: List<Pair<String, Float>>,
    items: List<com.azu.bookkeeper.domain.model.CategoryAmount>,
    names: Map<Long, String>,
    emptyText: String,
    accent: Color,
    captureRequest: Long,
    onCaptured: (android.graphics.Bitmap) -> Unit,
    onCaptureFailed: () -> Unit,
    onSliceClick: (Int) -> Unit,
    onRowClick: (Long) -> Unit
) {
    if (slices.isEmpty()) {
        EmptyState(emptyText)
        return
    }
    val graphicsLayer = rememberGraphicsLayer()
    val pageBackground = if (isSystemInDarkTheme()) DarkBackground else LightBackground
    LaunchedEffect(captureRequest) {
        if (captureRequest != 0L) {
            // 等一帧，确保最新一帧已经录制进 layer 再导出
            withFrameNanos { }
            val bitmap = runCatching { graphicsLayer.toImageBitmap().asAndroidBitmap() }.getOrNull()
            if (bitmap != null) onCaptured(bitmap) else onCaptureFailed()
        }
    }
    val totalFen = remember(items) { items.sumOf { it.amountFen } }
    val totalCount = remember(items) { items.sumOf { it.count } }
    val topItem = items.firstOrNull()
    val topName = topItem?.let { names[it.categoryId] ?: "未分类" }.orEmpty()

    Box(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawWithContent {
                    graphicsLayer.record { this@drawWithContent.drawContent() }
                    drawLayer(graphicsLayer)
                }
                .background(pageBackground)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SoftCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = accent.copy(alpha = 0.12f)
                        ) {
                            Text(
                                text = "共 ${items.size} 类 · $totalCount 笔",
                                style = MaterialTheme.typography.labelSmall,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    PieChartView(
                        slices = slices,
                        onSliceClick = onSliceClick,
                        centerTitle = totalLabel,
                        centerAmount = Money.format(totalFen),
                        centerCaption = "共 $totalCount 笔",
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (topItem != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Color(ChartPalette.colorAt(0)))
                            )
                            Text(
                                text = "最大项",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 6.dp)
                            )
                            Text(
                                text = topName,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                modifier = Modifier.weight(1f).padding(start = 6.dp)
                            )
                            Text(
                                text = Money.format(topItem.amountFen),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = " ${(topItem.ratio * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            SoftCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "分类排行",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "按金额从高到低",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    items.forEachIndexed { index, item ->
                        PieRankRow(
                            rank = index + 1,
                            name = names[item.categoryId] ?: "未分类",
                            count = item.count,
                            amountFen = item.amountFen,
                            ratio = item.ratio,
                            color = Color(ChartPalette.colorAt(index)),
                            onClick = { onRowClick(item.categoryId) }
                        )
                    }
                }
            }
        }
    }
}

/** v1.6.0：环形图配套排行行——分类色点 + 名称 + 金额 + 占比条 + 笔数 / 百分比。 */
@Composable
private fun PieRankRow(
    rank: Int,
    name: String,
    count: Int,
    amountFen: Long,
    ratio: Float,
    color: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(top = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (rank == 1) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                modifier = Modifier.weight(1f).padding(start = 8.dp)
            )
            Text(
                text = Money.format(amountFen),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, start = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.weight(1f)) {
                RatioBar(ratio = ratio, color = color)
            }
            Text(
                text = "${(ratio * 100).toInt()}% · $count 笔",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

/** 趋势页：粒度 / 图形切换 + 图表卡。 */
@Composable
private fun TrendTab(state: StatisticsViewModel.UiState, viewModel: StatisticsViewModel) {
    if (state.bundle.trends.isEmpty()) {
        EmptyState("当前范围没有趋势数据")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatsGranularity.entries.forEach { granularity ->
                    StatPill(
                        label = when (granularity) {
                            StatsGranularity.DAY -> "按天"
                            StatsGranularity.WEEK -> "按周"
                            StatsGranularity.MONTH -> "按月"
                        },
                        selected = state.granularity == granularity,
                        style = PillStyle.SOFT,
                        onClick = { viewModel.setGranularity(granularity) }
                    )
                }
                Box(modifier = Modifier.weight(1f))
                TrendMode.entries.forEach { mode ->
                    StatPill(
                        label = mode.label,
                        selected = state.trendMode == mode,
                        style = PillStyle.SOFT,
                        onClick = { viewModel.setTrendMode(mode) }
                    )
                }
            }
        }

        item {
            SoftCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "收支趋势",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "收入绿 / 支出红，点柱子可下钻",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            LegendDot("收入", IncomeGreen)
                            LegendDot("支出", ExpenseRed)
                        }
                    }
                    val pattern = when (state.granularity) {
                        StatsGranularity.DAY -> "MM-dd"
                        StatsGranularity.WEEK -> "MM-dd"
                        StatsGranularity.MONTH -> "yyyy-MM"
                    }
                    TrendChartView(
                        labels = state.bundle.trends.map { DateTimeUtils.format(it.bucketStart, pattern) },
                        incomeFen = state.bundle.trends.map { it.incomeFen },
                        expenseFen = state.bundle.trends.map { it.expenseFen },
                        mode = state.trendMode,
                        captureRequest = state.captureRequest,
                        onCaptured = viewModel::saveScreenshot,
                        onBucketClick = { viewModel.drillBucket(it) },
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(color))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp)
        )
    }
}

/** 分类明细：支出在前、收入在后，逐行带占比条。 */
@Composable
private fun CategoryTable(state: StatisticsViewModel.UiState, viewModel: StatisticsViewModel) {
    val expense = state.bundle.expenseByCategory
    val income = state.bundle.incomeByCategory
    if (expense.isEmpty() && income.isEmpty()) {
        EmptyState("当前范围没有分类数据")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (expense.isNotEmpty()) {
            item { SectionTitle("支出 · ${expense.size} 类") }
            item {
                SoftCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        expense.forEachIndexed { index, item ->
                            RankRow(
                                rank = index + 1,
                                name = state.categoryNames[item.categoryId] ?: "未分类",
                                count = item.count,
                                amountFen = item.amountFen,
                                ratio = item.ratio,
                                accent = ExpenseRed,
                                onClick = { viewModel.drillCategory(item.categoryId, BillType.EXPENSE) }
                            )
                        }
                    }
                }
            }
        }
        if (income.isNotEmpty()) {
            item { SectionTitle("收入 · ${income.size} 类") }
            item {
                SoftCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        income.forEachIndexed { index, item ->
                            RankRow(
                                rank = index + 1,
                                name = state.categoryNames[item.categoryId] ?: "未分类",
                                count = item.count,
                                amountFen = item.amountFen,
                                ratio = item.ratio,
                                accent = IncomeGreen,
                                onClick = { viewModel.drillCategory(item.categoryId, BillType.INCOME) }
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 账户分析：余额快照，负数为负债。 */
@Composable
private fun AccountTable(state: StatisticsViewModel.UiState, viewModel: StatisticsViewModel) {
    if (state.bundle.accounts.isEmpty()) {
        EmptyState("还没有账户数据")
        return
    }
    val total = state.bundle.accounts.sumOf { it.balanceFen }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            SoftCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "净资产",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = Money.format(total),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (total >= 0) IncomeGreen else ExpenseRed
                    )
                    Text(
                        text = "共 ${state.bundle.accounts.size} 个账户 · 点一行看该账户的账单",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
        item {
            SoftCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    state.bundle.accounts.forEach { account ->
                        val negative = account.balanceFen < 0L
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.drillAccount(account.accountId) }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(text = "💳", fontSize = 13.sp)
                            }
                            Text(
                                text = account.name,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f).padding(start = 10.dp),
                                maxLines = 1
                            )
                            Text(
                                text = Money.format(account.balanceFen),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (negative) ExpenseRed else IncomeGreen
                            )
                            Text(
                                text = "›",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 分组小标题。 */
@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp)
    )
}

/** 名次行：序号圆标 + 名称/笔数 + 金额 + 占比条。 */
@Composable
private fun RankRow(
    rank: Int,
    name: String,
    count: Int,
    amountFen: Long,
    ratio: Float,
    accent: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(top = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(if (rank <= 3) accent.copy(alpha = 0.16f) else Color.Transparent),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "$rank",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (rank <= 3) accent else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
                maxLines = 1
            )
            Text(
                text = "$count 笔",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp)
            )
            Text(
                text = Money.format(amountFen),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        Row(modifier = Modifier.fillMaxWidth().padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f)) {
                RatioBar(ratio = ratio, color = accent)
            }
            Text(
                text = "${(ratio * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

/** 细占比条，与「我的」页同款（v1.7.0：入场生长 720ms）。 */
@Composable
private fun RatioBar(ratio: Float, color: Color) {
    AuroraLinearProgress(
        progress = ratio,
        modifier = Modifier.fillMaxWidth(),
        color = color.copy(alpha = 0.88f),
        trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        height = 4.dp
    )
}
