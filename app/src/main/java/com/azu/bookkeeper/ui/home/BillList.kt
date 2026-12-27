package com.azu.bookkeeper.ui.home

import com.azu.bookkeeper.ui.common.auroraEnter
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.CutePill
import com.azu.bookkeeper.ui.common.SoftCard
import com.azu.bookkeeper.ui.theme.AmountStyle
import com.azu.bookkeeper.ui.theme.ExpenseRed
import com.azu.bookkeeper.ui.theme.IncomeGreen
import com.azu.bookkeeper.ui.theme.TransferGray

/** 账单列表：日期分组 + 当日收入/支出/净额小计 + 右滑/长按删除 + 加载更多。 */
@Composable
fun BillList(
    groups: List<HomeViewModel.DayGroup>,
    onBillClick: (Long) -> Unit,
    onSwipeDelete: (Long) -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    /** 还有没有更多：false 时连「加载更多」按钮都不显示，避免点了没反应的错觉。 */
    hasMore: Boolean = true,
    /** C 组：折叠状态与切换回调。默认值为兼容旧调用点。 */
    collapsedMonths: Set<String> = emptySet(),
    collapsedDays: Set<Long> = emptySet(),
    onToggleMonth: (String) -> Unit = {},
    onToggleDay: (Long) -> Unit = {}
) {
    LazyColumn(modifier = modifier.fillMaxWidth()) {
        var lastMonth = ""
        groups.forEach { group ->
            val month = BillCollapse.monthKey(group.dayStart)
            // 月分组头：同月只渲染一次；key 稳定唯一（month_yyyymm）
            if (month != lastMonth) {
                lastMonth = month
                val (monthIncome, monthExpense) = BillCollapse.monthTotals(groups, month)
                item(key = BillCollapse.monthItemKey(month)) {
                    MonthHeader(
                        month = month,
                        collapsed = month in collapsedMonths,
                        incomeFen = monthIncome,
                        expenseFen = monthExpense,
                        onClick = { onToggleMonth(month) }
                    )
                }
            }
            // 月折叠：跳过该月所有日 header 与账单行（不影响全局统计，那部分在 UiState 里算）
            if (month in collapsedMonths) return@forEach
            val dayCollapsed = group.dayStart in collapsedDays
            item(key = BillCollapse.dayItemKey(group.dayStart)) {
                DayHeader(
                    group = group,
                    collapsed = dayCollapsed,
                    onClick = { onToggleDay(group.dayStart) }
                )
            }
            if (dayCollapsed) {
                // 折叠日：显示占位行，点击可展开
                item(key = "day_placeholder_${group.dayStart}") {
                    CollapsedDayPlaceholder(group) { onToggleDay(group.dayStart) }
                }
            } else {
                items(items = group.bills, key = { it.billId }) { bill ->
                    SwipeDismissableBillRow(
                        bill = bill,
                        onClick = { onBillClick(bill.billId) },
                        onLongClick = { onSwipeDelete(bill.billId) },
                        onSwipeDelete = onSwipeDelete
                    )
                }
            }
        }
        if (hasMore) {
            item(key = "load_more") {
                CuteOutlinedButton(
                    onClick = onLoadMore,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)
                ) { Text("加载更多") }
            }
        } else if (groups.isNotEmpty()) {
            item(key = "list_end") {
                Text(
                    text = "— 到底了 —",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp)
                )
            }
        }
    }
}

/**
 * 可右滑删除的账单条目：
 * - 右滑（EndToStart）露出粉色「删除」背景；
 * - 滑到底只回调 [onSwipeDelete] 给上层弹确认框，不直接删除；
 * - confirmValueChange 返回 false 让条目回弹复位，取消滑动也自动归位。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeDismissableBillRow(
    bill: Bill,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSwipeDelete: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) {
                // 只上报待删账单，真正的删除由上层确认对话框触发
                onSwipeDelete(bill.billId)
            }
            // 返回 false：无论确认还是取消，条目都会回弹到原位
            false
        }
    )
    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            // v1.7.9：前景 SoftCard 为半透明极光玻璃，背景常显会透过卡片漏出粉色顶条与「删除」字；
            // 仅在确有水平滑动位移（>1px）时绘制背景，静止/回弹归零时完全透明。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (kotlin.math.abs(runCatching { dismissState.requireOffset() }.getOrDefault(0f)) > 1f) 1f else 0f
                    }
            ) { SwipeDeleteBackground() }
        }
    ) {
        BillRow(bill = bill, onClick = onClick, onLongClick = onLongClick)
    }
}

/** 右滑露出的删除背景：主色圆角容器 + 白色「删除」文字，圆角 20dp 与条目卡片一致。 */
@Composable
private fun SwipeDeleteBackground() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.CenterEnd
    ) {
        Text(
            text = "删除",
            color = MaterialTheme.colorScheme.onPrimary,
            style = MaterialTheme.typography.labelLarge
        )
    }
}

/** C2：月分组头——显示 2026年12月、折叠箭头、月支出 / 月收入，点击切换月折叠。 */
@Composable
private fun MonthHeader(
    month: String,
    collapsed: Boolean,
    incomeFen: Long,
    expenseFen: Long,
    onClick: () -> Unit
) {
    val parts = month.split("-")
    val label = if (parts.size == 2) "${parts[0]}年${parts[1]}月" else month
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (collapsed) "▸ $label" else "▾ $label",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        CutePill(text = "收 ${Money.format(incomeFen)}", color = IncomeGreen)
        CutePill(
            text = "支 ${Money.format(expenseFen)}",
            color = ExpenseRed,
            modifier = Modifier.padding(start = 6.dp)
        )
    }
}

/** C3：日 header 可点击折叠；收支 pill 保留。 */
@Composable
private fun DayHeader(
    group: HomeViewModel.DayGroup,
    collapsed: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = if (collapsed) {
                    "▸ ${DateTimeUtils.formatDateHeader(group.dayStart)}"
                } else {
                    "▾ ${DateTimeUtils.formatDateHeader(group.dayStart)}"
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f)
            )
            CutePill(text = "收 ${Money.format(group.incomeFen)}", color = IncomeGreen)
            CutePill(
                text = "支 ${Money.format(group.expenseFen)}",
                color = ExpenseRed,
                modifier = Modifier.padding(start = 6.dp)
            )
        }
        HorizontalDivider(
            modifier = Modifier.padding(top = 10.dp),
            color = MaterialTheme.colorScheme.outlineVariant,
            thickness = 1.dp
        )
    }
}

/** C3：折叠日的占位行，显示笔数与支出小计，点击展开。 */
@Composable
private fun CollapsedDayPlaceholder(
    group: HomeViewModel.DayGroup,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        Text(
            text = BillCollapse.collapsedDayPlaceholder(group),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 支出红、收入绿、转账灰（中国记账语义色，随深浅主题切换）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BillRow(
    bill: Bill,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val amountColor = when (bill.billType) {
        BillType.EXPENSE -> ExpenseRed
        BillType.INCOME -> IncomeGreen
        BillType.TRANSFER -> TransferGray
    }
    val sign = when (bill.billType) {
        BillType.EXPENSE -> "-"
        BillType.INCOME -> "+"
        BillType.TRANSFER -> ""
    }
    SoftCard(
        // v1.3.9：列表行不画阴影（每行一条 shadow 是滑动掉帧的主因）
        flat = true,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .auroraEnter(offsetY = 8.dp)
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = bill.remark.ifBlank { bill.billType.label },
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "$sign${Money.format(bill.amountFen)}",
                    color = amountColor,
                    style = AmountStyle,
                    textAlign = TextAlign.End
                )
            }
            Text(
                text = "${bill.billType.label} · ${DateTimeUtils.format(bill.billTime, "HH:mm")} · ${bill.source.label}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}
