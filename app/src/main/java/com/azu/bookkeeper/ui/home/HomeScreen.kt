package com.azu.bookkeeper.ui.home

import com.azu.bookkeeper.ui.common.SoftCard
import androidx.compose.foundation.layout.height
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.azu.bookkeeper.R
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.ui.common.AnimatedMoney
import com.azu.bookkeeper.ui.common.ConfirmDialog
import com.azu.bookkeeper.ui.common.EmptyState
import com.azu.bookkeeper.ui.common.auroraSheen
import com.azu.bookkeeper.ui.navigation.Screen

/**
 * 首页。
 *
 * 操作逻辑这轮理顺了三处：
 * 1. 顶栏：左边账本名（点击就切换，带 ▾ 暗示可点），右边搜索——原来账本是个粉色大按钮，占地方还像主操作；
 * 2. 概览卡：整张卡可点，进统计报表；原来点它没反应，用户只能去底部 tab 找；
 * 3. 记一笔：FAB 直接打开表单（带金额键盘），不再先落一条 0 元占位再让你去详情页补——
 *    那条路径会留下空账单，还得靠返回时清理。极简记账仍保留给快捷方式/通知用。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    navController: NavController,
    viewModel: HomeViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // v1.4.1：App 常驻跨过自然月零点后，回到前台必须把「本月支出」切到新月份。
    // 只靠进入账本时算一次的时间窗会一直显示上月数字（用户实测反馈）。
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshMonthIfNeeded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 删除失败等提示 3 秒自动消失；原来只能等下一次增删操作才被清掉
    LaunchedEffect(state.message) {
        if (state.message != null) {
            kotlinx.coroutines.delay(3_000L)
            viewModel.consumeMessage()
        }
    }

    var bookMenuExpanded by remember { mutableStateOf(false) }
    // 待删除账单 ID：滑动删除 / 长按删除都会先记录到这里，经确认对话框后再真正删除
    var pendingDelete by remember { mutableStateOf<Long?>(null) }
    val currentBook = state.books.firstOrNull { it.bookId == state.bookId }
    // v1.3.9：dayGroups / 合计都已随状态算好，这里只取一次，不再每次重组重算
    val groups = state.dayGroups
    // 概览卡显示严格「本月」口径（与「我的」/统计页一致）：不能用可见账单合计，
    // 列表分页会把上个月金额也滚进可见范围，导致「本月支出」残留上月数字。
    val totalIncome = state.monthIncomeFen
    val totalExpense = state.monthExpenseFen

    // 今日小结：直接从已加载的分组里取今天那一组，不额外查库
    val todayStart = DateTimeUtils.startOfDay(DateTimeUtils.nowMillis())
    val todayGroup = groups.firstOrNull { it.dayStart == todayStart }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { bookMenuExpanded = true }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = currentBook?.name ?: "选择账本",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = " ▾",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        DropdownMenu(
                            expanded = bookMenuExpanded,
                            onDismissRequest = { bookMenuExpanded = false },
                            modifier = Modifier.width(200.dp)
                        ) {
                            state.books.forEach { book ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (book.bookId == state.bookId) "✓ ${book.name}" else book.name,
                                            color = if (book.bookId == state.bookId) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            }
                                        )
                                    },
                                    onClick = {
                                        viewModel.switchBook(book.bookId)
                                        bookMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                },
                actions = {
                    TextButton(onClick = { navController.navigate(Screen.Search.route) }) {
                        Text(text = "🔍", fontSize = 17.sp)
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    // 直接进表单：金额框自动聚焦，写完就存；不再产生 0 元占位账单
                    navController.navigate(Screen.billEdit(0L))
                },
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                elevation = FloatingActionButtonDefaults.elevation(
                    defaultElevation = 4.dp,
                    pressedElevation = 2.dp
                )
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_fab_add),
                    contentDescription = "记一笔",
                    tint = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            OverviewCard(
                expenseFen = totalExpense,
                incomeFen = totalIncome,
                todayExpenseFen = todayGroup?.expenseFen ?: 0L,
                todayCount = todayGroup?.bills?.size ?: 0,
                onClick = { navController.navigate(Screen.Statistics.route) }
            )

            // v1.7.2：近 7 日支出柱状条（方案 H 补齐），数据取自已加载日分组
            WeekBarCard(dayGroups = groups)

            // A1：预算已常驻底部 Tab，这里不再重复放一个跳转入口
            ShortcutRow(
                onAccounts = { navController.navigate(Screen.Accounts.route) },
                onBooks = { navController.navigate(Screen.Books.route) },
                onImport = { navController.navigate(Screen.Import.route) }
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "账单明细",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                // B3：删掉「已显示 N 笔」——列表自己就能看出条数，这行只占首屏高度
            }

            state.message?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
                )
            }

            if (state.bills.isEmpty()) {
                EmptyState(message = "还没有账单，点右下角 + 记第一笔")
            } else {
                BillList(
                    groups = groups,
                    onBillClick = { id -> navController.navigate(Screen.billDetail(id)) },
                    onSwipeDelete = { id -> pendingDelete = id },
                    onLoadMore = { viewModel.loadMore() },
                    hasMore = state.hasMore,
                    collapsedMonths = state.collapsedMonths,
                    collapsedDays = state.collapsedDays,
                    onToggleMonth = { month -> viewModel.toggleMonth(month) },
                    onToggleDay = { dayStart -> viewModel.toggleDay(dayStart) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    pendingDelete?.let { billId ->
        ConfirmDialog(
            title = "删除账单",
            message = "删除后将回滚账户余额，此操作不可恢复。确认删除？\n" +
                "若这笔是识屏记错了，点「又记错了！」同样删除，并会登记为识别错误帮助后续更准。",
            confirmText = "确认删除",
            extraText = "又记错了！",
            onExtra = {
                viewModel.deleteBillAsMisrecord(billId)
                pendingDelete = null
            },
            onConfirm = {
                viewModel.deleteBill(billId)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

/**
 * 概览卡（A2 + B1 紧凑单行式，整卡高度 ≤ 88dp）。
 *
 * A2：收入 / 结余与统计页 StatsSummaryCards 完全重复，这里不再双列大数字展示，
 *     只留本月支出（主要数据）+ 今天一行统计；收入 / 结余数据仍由 HomeViewModel 原样传入，
 *     数据流一个字没动，只是不在首页重复渲染。
 * B1：删掉 18dp 纵向内边距与 displaySmall 大字，改成左侧 titleLarge 加粗、右侧两行 labelSmall，
 *     整卡仍可点进统计、仍保留渐变背景。
 */
@Composable
private fun OverviewCard(
    expenseFen: Long,
    incomeFen: Long,
    todayExpenseFen: Long,
    todayCount: Int,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
                )
            )
            .auroraSheen()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 左侧：本月支出是主角
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "本月支出",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.82f)
            )
            AnimatedMoney(
                fen = expenseFen,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary
            )
        }
        // 右侧：两行小字，数据仍来自原有状态（收入/结余只在这里压缩显示，统计页保留完整卡片）
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = "收 ${Money.format(incomeFen)} · 余 ${Money.format(incomeFen - expenseFen)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.82f)
            )
            Text(
                text = if (todayCount > 0) {
                    "今天 $todayCount 笔 · 支 ${Money.format(todayExpenseFen)}"
                } else {
                    "今天还没有记账"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.82f)
            )
        }
    }
}

/** 三个快捷入口（A1 删预算+B2 降高）：图标 + 文字，方块圆角，一眼能认。 */
@Composable
private fun ShortcutRow(
    onAccounts: () -> Unit,
    onBooks: () -> Unit,
    onImport: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ShortcutItem("💳", "资产", onAccounts, Modifier.weight(1f))
        ShortcutItem("📚", "账本", onBooks, Modifier.weight(1f))
        ShortcutItem("📥", "导入", onImport, Modifier.weight(1f))
    }
}

@Composable
private fun ShortcutItem(
    emoji: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center
        ) {
            Text(text = emoji, fontSize = 12.sp)
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

/** v1.7.2：首页近 7 日支出柱状条（方案 H 补齐），默认按日分组数据生长。 */
@Composable
private fun WeekBarCard(dayGroups: List<HomeViewModel.DayGroup>) {
    val days = remember(dayGroups) {
        val byStart = dayGroups.associate { it.dayStart to it.expenseFen }
        val todayStart = DateTimeUtils.startOfDay(DateTimeUtils.nowMillis())
        (6 downTo 0).map { offset ->
            val start = todayStart - offset * 86_400_000L
            start to (byStart[start] ?: 0L)
        }
    }
    val maxFen = days.maxOfOrNull { it.second } ?: 0L
    SoftCard(flat = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "近 7 日支出",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "合计 ${Money.format(days.sumOf { it.second })}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                days.forEachIndexed { index, (start, fen) ->
                    val target = if (maxFen > 0L) (fen.toFloat() / maxFen).coerceIn(0.10f, 1f) else 0.10f
                    var entered by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) { entered = true }
                    val barFraction by animateFloatAsState(
                        targetValue = if (entered) target else 0f,
                        animationSpec = tween(720, easing = FastOutSlowInEasing),
                        label = "weekBar$index"
                    )
                    val isToday = index == days.lastIndex
                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height((48f * barFraction).coerceAtLeast(2f).dp)
                                    .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 3.dp, bottomEnd = 3.dp))
                                    .background(
                                        if (isToday) {
                                            Brush.verticalGradient(
                                                listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
                                            )
                                        } else {
                                            Brush.verticalGradient(
                                                listOf(
                                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.72f),
                                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.42f)
                                                )
                                            )
                                        }
                                    )
                            )
                        }
                        Text(
                            text = if (isToday) "今" else DateTimeUtils.format(start, "d"),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isToday) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        }
    }
}
