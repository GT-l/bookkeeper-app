package com.azu.bookkeeper.ui.common

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.azu.bookkeeper.ui.theme.AuroraEffects
import com.azu.bookkeeper.ui.theme.AuroraPalette

/** 弹窗内按钮自动切紧凑胶囊，避免按钮宽高把弹窗撑大；普通页面按钮不受影响。 */
internal val LocalAuroraDialogCompact = compositionLocalOf { false }

/**
 * 极光玻璃弹窗（v1.7.4 重做：全站唯一弹窗外观，尺寸不比 v1.7.3 大）。
 *
 * 与 Material3 AlertDialog 参数对齐，可直接逐处替换调用：
 * - 暖紫半透明遮罩 + 28dp 圆角玻璃卡 + 顶部极光晕染（叠加在卡片背景上，**不占布局高度**）；
 * - 标题左侧玫瑰粉竖条锚点，内容区与按钮区紧凑排布，按钮固定在底部不随长内容滚走；
 * - 入场 0.92→1 spring 回弹 + 180ms 淡入；关闭「极光动效」时直接落终态；
 * - `usePlatformDefaultWidth = false`，避免部分 ROM 上弹窗被挤成窄条；
 * - 按钮槽位请统一用 [AuroraDialogConfirm] / [AuroraDialogDismiss] 或紧凑胶囊按钮，文字强制单行。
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

    val baseFill = if (containerColor != Color.Unspecified) {
        Brush.linearGradient(
            listOf(
                containerColor.copy(alpha = 0.97f),
                containerColor.copy(alpha = 0.93f)
            )
        )
    } else if (dark) {
        Brush.linearGradient(
            listOf(
                Color(0xFF3B3446).copy(alpha = 0.97f),
                Color(0xFF2E2838).copy(alpha = 0.95f)
            )
        )
    } else {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.97f),
                Color(0xFFFDF5FA).copy(alpha = 0.92f)
            )
        )
    }
    val glassEdge = if (dark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.95f)
    val crownAlpha = if (dark) 0.26f else if (containerColor != Color.Unspecified) 0.12f else 0.34f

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
                .shadow(
                    elevation = 14.dp,
                    shape = shape,
                    ambientColor = AuroraPalette.BlobLavender.copy(alpha = 0.38f),
                    spotColor = Color(0xFF8A5C78).copy(alpha = 0.24f)
                )
                .clip(shape)
                .background(baseFill)
                .border(1.dp, glassEdge, shape)
        ) {
            // 顶部极光晕染：与内容重叠，绝不额外增加弹窗高度
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(54.dp)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                AuroraPalette.BlobPink.copy(alpha = crownAlpha),
                                AuroraPalette.BlobLavender.copy(alpha = crownAlpha * 0.85f),
                                AuroraPalette.BlobMint.copy(alpha = crownAlpha * 0.55f),
                                AuroraPalette.BlobPeach.copy(alpha = crownAlpha * 0.65f)
                            )
                        )
                    )
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 470.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 22.dp, vertical = 16.dp)
                ) {
                    if (icon != null) {
                        Box(modifier = Modifier.padding(bottom = 8.dp)) { icon() }
                    }
                    if (title != null) {
                        Row(
                            modifier = Modifier.padding(bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(18.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(
                                                MaterialTheme.colorScheme.primary,
                                                MaterialTheme.colorScheme.secondary
                                            )
                                        )
                                    )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(modifier = Modifier.weight(1f)) { title() }
                        }
                    }
                    if (text != null) {
                        Box(modifier = Modifier.padding(bottom = 16.dp)) { text() }
                    }
                }
                CompositionLocalProvider(LocalAuroraDialogCompact provides true) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        dismissButton?.invoke()
                        confirmButton()
                    }
                }
            }
        }
    }
}

/** 弹窗主按钮：统一用极光渐变胶囊，不再出现裸 TextButton，文字强制单行。 */
@Composable
fun AuroraDialogConfirm(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    CutePrimaryButton(onClick = onClick, enabled = enabled) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
        )
    }
}

/** 弹窗次按钮：统一用极光描边胶囊，文字强制单行。 */
@Composable
fun AuroraDialogDismiss(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    CuteOutlinedButton(onClick = onClick, enabled = enabled) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false
        )
    }
}
