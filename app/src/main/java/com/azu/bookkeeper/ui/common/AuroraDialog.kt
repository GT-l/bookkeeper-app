package com.azu.bookkeeper.ui.common

import com.azu.bookkeeper.ui.common.CutePrimaryButton
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.azu.bookkeeper.ui.theme.AuroraEffects

/**
 * 极光玻璃弹窗（v1.7.3：替换全站 Material AlertDialog）。
 *
 * 与 Material3 AlertDialog 参数对齐，可直接逐处替换调用：
 * - 半透明遮罩 + 玻璃渐变卡（白→半透 / 深色紫灰）+ 1dp 高光描边；
 * - 入场 0.92→1 spring 回弹 + 180ms 淡入；关闭「极光动效」时直接落终态；
 * - `usePlatformDefaultWidth = false`，避免部分 ROM 上弹窗被挤成窄条；
 * - 按钮顺序保持 Material 习惯：dismiss 在左、confirm 在右。
 */
@Composable
fun AuroraDialog(
    onDismissRequest: () -> Unit,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    shape: Shape = RoundedCornerShape(28.dp),
    containerColor: Color = Color.Unspecified,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false)
) {
    val context = LocalContext.current
    val motion = AuroraEffects.isEnabled(context)
    val dark = isSystemInDarkTheme()
    var entered by remember { mutableStateOf(!motion) }
    LaunchedEffect(Unit) { entered = true }

    val scale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.92f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 320f),
        label = "auroraDialogScale"
    )
    val alpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "auroraDialogAlpha"
    )

    val glassFill = if (containerColor != Color.Unspecified) {
        Brush.linearGradient(listOf(containerColor, containerColor))
    } else if (dark) {
        Brush.linearGradient(
            listOf(
                Color(0xFF3B3446).copy(alpha = 0.97f),
                Color(0xFF2E2838).copy(alpha = 0.95f)
            )
        )
    } else {
        Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0.96f), Color.White.copy(alpha = 0.80f))
        )
    }
    val glassEdge = if (dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.90f)

    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .padding(horizontal = 24.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    this.alpha = alpha
                }
                .clip(shape)
                .background(glassFill)
                .border(1.dp, glassEdge, shape)
                .padding(horizontal = 22.dp, vertical = 20.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            ) {
                if (icon != null) {
                    Box(modifier = Modifier.padding(bottom = 10.dp)) { icon() }
                }
                if (title != null) {
                    Box(modifier = Modifier.padding(bottom = 12.dp)) { title() }
                }
                if (text != null) {
                    Box(modifier = Modifier.padding(bottom = 20.dp)) { text() }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    dismissButton?.invoke()
                    confirmButton()
                }
            }
        }
    }
}
