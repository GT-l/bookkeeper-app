package com.azu.bookkeeper.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.azu.bookkeeper.core.QuickGestureCodes
import com.azu.bookkeeper.core.ShakeActions
import com.azu.bookkeeper.core.ShakeSensitivity
import com.azu.bookkeeper.ui.common.AppTopBar
import com.azu.bookkeeper.ui.common.AuroraSelectPill
import com.azu.bookkeeper.ui.common.CutePrimaryButton
import com.azu.bookkeeper.ui.common.SoftCard
import com.azu.bookkeeper.ui.common.auroraEnter
import com.azu.bookkeeper.ui.theme.AuroraPalette

/** 快捷手势选择页：只列本机真正支持的手势，不启用触摸探索模式，不干扰正常操作（v1.7.4 极光玻璃重做）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickGestureSettingsScreen(
    viewModel: QuickGestureViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshPermission()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val systemSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { viewModel.refreshPermission() }

    Scaffold(topBar = { AppTopBar("快捷手势") }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(16.dp)
        ) {
            SettingsHero(
                title = "快捷手势",
                subtitle = "一抬手就记一笔，不用翻 App",
                emoji = "✨"
            )

            SettingsGroup(
                title = "选一个触发方式",
                subtitle = "只显示这台手机支持的手势",
                delayMillis = 60
            ) {
                state.options.forEachIndexed { index, option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = state.selected == option.code,
                                enabled = option.supported,
                                onClick = { viewModel.select(option.code) }
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = state.selected == option.code,
                            onClick = null,
                            enabled = option.supported
                        )
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(
                                text = option.label + if (option.supported) "" else "（本机不支持）",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = option.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (index != state.options.lastIndex) {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = AuroraPalette.InkFaint.copy(alpha = 0.20f)
                        )
                    }
                }
            }

            if (state.selected == QuickGestureCodes.SHAKE) {
                SettingsGroup(
                    title = "摇一摇触发后",
                    subtitle = "直接开表单，或先试一次识屏",
                    delayMillis = 120,
                    modifier = Modifier.padding(top = 12.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(ShakeActions.OPEN_FORM, ShakeActions.SCREEN_CAPTURE).forEach { action ->
                            AuroraSelectPill(
                                text = ShakeActions.label(action),
                                selected = state.shakeAction == action,
                                onClick = { viewModel.setShakeAction(action) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Text(
                        "识屏失败或未授权时会自动打开表单，让你手动输入。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }

                SettingsGroup(
                    title = "灵敏度",
                    subtitle = "容易误触就调「稳」",
                    delayMillis = 160,
                    modifier = Modifier.padding(top = 12.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ShakeSensitivity.ALL.forEach { level ->
                            AuroraSelectPill(
                                text = ShakeSensitivity.label(level),
                                selected = state.shakeSensitivity == level,
                                onClick = { viewModel.setShakeSensitivity(level) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Text(
                        ShakeSensitivity.description(state.shakeSensitivity) +
                            " · 只在前台亮屏时响应，熄屏不会触发",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }
            }

            if (state.needsAccessibility) {
                SoftCard(
                    tint = AuroraPalette.BlobPeach.copy(alpha = 0.34f),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).auroraEnter(delayMillis = 200)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "指纹手势需要「读屏服务」在系统中保持开启。摇一摇不用开无障碍。",
                            style = MaterialTheme.typography.bodySmall
                        )
                        CutePrimaryButton(
                            onClick = { systemSettingsLauncher.launch(viewModel.accessibilitySettingsIntent()) },
                            modifier = Modifier.padding(top = 8.dp)
                        ) { Text("去开启读屏服务") }
                    }
                }
            }

            state.message?.let { msg ->
                SettingsTipCard(
                    text = msg,
                    modifier = Modifier.padding(top = 12.dp).clickable { viewModel.clearMessage() }
                )
            }
        }
    }
}
