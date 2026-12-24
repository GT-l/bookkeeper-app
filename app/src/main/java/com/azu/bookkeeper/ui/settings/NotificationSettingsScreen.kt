package com.azu.bookkeeper.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.azu.bookkeeper.data.local.datastore.NotificationDisplayStyles
import com.azu.bookkeeper.ui.common.AppTopBar
import com.azu.bookkeeper.ui.common.AuroraSelectPill

/** 通知栏显示内容设置：选样式 + 勾选要显示的项目，改动即时生效（v1.7.4 极光玻璃重做）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationSettingsScreen(
    viewModel: NotificationSettingsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val prefs = state.prefs

    Scaffold(topBar = { AppTopBar("通知栏显示内容") }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(16.dp)
        ) {
            SettingsHero(
                title = "常驻通知",
                subtitle = "支出 · 预算 · 最近一笔，抬眼就看见",
                emoji = "🔔"
            )

            SettingsGroup(
                title = "通知样式",
                subtitle = "换一种卡片排布，改动即时生效",
                delayMillis = 60
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    NotificationDisplayStyles.ALL.forEach { style ->
                        AuroraSelectPill(
                            text = NotificationDisplayStyles.label(style),
                            selected = prefs.style == style,
                            onClick = { viewModel.setStyle(style) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            SettingsGroup(
                title = "显示项目",
                subtitle = "不想看的项直接关掉",
                delayMillis = 120,
                modifier = Modifier.padding(top = 12.dp)
            ) {
                SettingsSwitchRow("今日支出", prefs.showToday, { viewModel.setToday(it) })
                SettingsSwitchRow("本月支出", prefs.showMonth, { viewModel.setMonth(it) })
                SettingsSwitchRow("预算剩余", prefs.showBudget, { viewModel.setBudget(it) })
                SettingsSwitchRow("最近一笔", prefs.showLastBill, { viewModel.setLastBill(it) })
                SettingsSwitchRow("今日笔数", prefs.showCount, { viewModel.setCount(it) })
                SettingsSwitchRow("「记一笔」按钮", prefs.showQuickAdd, { viewModel.setQuickAdd(it) })
                SettingsSwitchRow(
                    "「显示/隐藏悬浮球」按钮",
                    prefs.showBallToggle,
                    { viewModel.setBallToggle(it) },
                    showDivider = false
                )
            }

            SettingsTipCard(
                text = "需打开「启用自动记账」才会出现常驻通知。",
                modifier = Modifier.padding(top = 12.dp)
            )
        }
    }
}
