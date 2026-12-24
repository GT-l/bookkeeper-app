package com.azu.bookkeeper.ui.common

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.ui.theme.AuroraEffects
import com.azu.bookkeeper.ui.theme.AuroraPalette

/**
 * 极光动效总开关（跟随设置页「极光动效」）。
 * 关闭时所有动效组件直接渲染终态，不驱动任何无限动画。
 */
@Composable
fun rememberAuroraEnabled(): Boolean {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AuroraEffects.ensureLoaded(context) }
    val enabled by AuroraEffects.enabled.collectAsState()
    return enabled
}

/**
 * 金额滚动：数值变化时从旧值滚到新值（520ms，FastOutSlowIn）。
 *
 * 用 0..1 进度做插值再 Long 运算，避免 Float 直接存「分」时超过 24 位精度上限（>¥16.7 万）掉尾数。
 * 首次进入从 0 滚到当前值；开关关闭时直接显示终值。
 */
@Composable
fun AnimatedMoney(
    fen: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleLarge,
    fontWeight: FontWeight = FontWeight.Bold,
    color: Color = Color.Unspecified,
    animated: Boolean = rememberAuroraEnabled()
) {
    val progress = remember { Animatable(1f) }
    val from = remember { LongArray(1) { 0L } }
    LaunchedEffect(fen, animated) {
        if (!animated) {
            from[0] = fen
            progress.snapTo(1f)
            return@LaunchedEffect
        }
        val start = from[0]
        if (start == fen) {
            progress.snapTo(1f)
            return@LaunchedEffect
        }
        progress.snapTo(0f)
        progress.animateTo(1f, tween(AuroraPalette.COUNT_UP_MS, easing = FastOutSlowInEasing))
        from[0] = fen
    }
    val p = progress.value
    val shown = if (p >= 1f) fen else from[0] + ((fen - from[0]) * p).toLong()
    Text(
        text = Money.format(shown),
        modifier = modifier,
        style = style,
        fontWeight = fontWeight,
        color = color,
        maxLines = 1,
        softWrap = false
    )
}

/**
 * 线性进度条（带入场生长 / 变化过渡）：0 → 目标值 720ms。
 *
 * 轨道与填充都用圆角胶囊，填充可叠一层从左到右的柔和高光。
 * progress 允许 >1（超支），渲染时封顶 100%。
 */
@Composable
fun AuroraLinearProgress(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    height: Dp = 8.dp,
    animated: Boolean = rememberAuroraEnabled()
) {
    val target = progress.coerceIn(0f, 1f)
    // 首次组合先落 0，下一帧切到目标值，animateFloatAsState 就会从 0 持续长到目标（720ms）。
    var entered by remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val value by animateFloatAsState(
        targetValue = if (entered) target else 0f,
        animationSpec = tween(AuroraPalette.GROW_MS, easing = FastOutSlowInEasing),
        label = "auroraProgress"
    )
    val shown = if (animated) value else target
    Canvas(modifier = modifier.height(height)) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val r = size.height / 2f
        drawRoundRect(color = trackColor, cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r))
        val w = size.width * shown
        if (w > 0f) {
            drawRoundRect(
                brush = Brush.horizontalGradient(listOf(color, color.copy(alpha = 0.82f))),
                size = Size(w.coerceAtLeast(size.height), size.height),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r)
            )
        }
    }
}

/**
 * 环形进度（Canvas 自绘，起始 -90° 顺时针，圆头）。
 * 用于预算页 / 统计页主卡：0 → progress 900ms 扫过；超支（>1）由调用方换色并封顶。
 * 圆心内容用 [content] 叠放（保持 Compose Text，截图也能录到）。
 */
@Composable
fun AuroraRingProgress(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    strokeWidth: Dp = 12.dp,
    animated: Boolean = rememberAuroraEnabled(),
    content: @Composable BoxScope.() -> Unit = {}
) {
    val target = progress.coerceIn(0f, 1f)
    var entered by remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val value by animateFloatAsState(
        targetValue = if (entered) target else 0f,
        animationSpec = tween(AuroraPalette.RING_MS, easing = FastOutSlowInEasing),
        label = "auroraRing"
    )
    val shown = if (animated) value else target
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = strokeWidth.toPx()
            val radius = (minOf(size.width, size.height) - stroke) / 2f
            if (radius <= 0f) return@Canvas
            val center = Offset(size.width / 2f, size.height / 2f)
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(center.x - radius, center.y - radius),
                size = Size(radius * 2f, radius * 2f),
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
            if (shown > 0.001f) {
                drawArc(
                    color = color,
                    startAngle = -90f,
                    sweepAngle = 360f * shown,
                    useCenter = false,
                    topLeft = Offset(center.x - radius, center.y - radius),
                    size = Size(radius * 2f, radius * 2f),
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }
        }
        content()
    }
}

/**
 * 主卡流光：一条斜向白色半透明光带每 5.6s 从左扫到右。
 *
 * 用法：`Modifier.clip(shape).background(渐变).auroraSheen().padding(...)`，
 * 必须放在 clip 之后才会被卡片轮廓裁掉；关闭动效时不绘制任何东西。
 */
@Composable
fun Modifier.auroraSheen(enabled: Boolean = rememberAuroraEnabled()): Modifier {
    if (!enabled) return this
    val transition = rememberInfiniteTransition(label = "sheen")
    val x by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(AuroraPalette.SHEEN_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sheenX"
    )
    return this.drawWithContent {
        drawContent()
        val band = size.width * 0.38f
        val startX = -band + (size.width + band * 2f) * x
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0f),
                    Color.White.copy(alpha = 0.20f),
                    Color.White.copy(alpha = 0f)
                ),
                start = Offset(startX, 0f),
                end = Offset(startX + band, size.height * 0.7f)
            ),
            size = size
        )
    }
}

/**
 * 操作反馈弹跳：触发器变化时从 1.06 弹回 1（spring 阻尼 0.45，回弹一下即止）。
 * 用于记一笔金额输入、保存按钮等需要「手感」的瞬间。
 */
@Composable
fun rememberBounceScale(
    trigger: Any?,
    enabled: Boolean = rememberAuroraEnabled(),
    peak: Float = 1.06f
): Float {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(trigger, enabled) {
        if (!enabled) {
            scale.snapTo(1f)
            return@LaunchedEffect
        }
        scale.snapTo(peak)
        scale.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.45f, stiffness = 520f)
        )
    }
    return scale.value
}

/**
 * 统一入场动效：淡入 + 上移 + 轻微缩放（320ms，可错峰 delay）。
 * 首次组合从 0 播到 1，列表项 / 卡片入场不生硬；关闭「极光动效」时直接落终态。
 */
@Composable
fun Modifier.auroraEnter(
    delayMillis: Int = 0,
    offsetY: Dp = 10.dp,
    enabled: Boolean = rememberAuroraEnabled()
): Modifier {
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val progress by animateFloatAsState(
        targetValue = if (entered || !enabled) 1f else 0f,
        animationSpec = tween(
            durationMillis = 320,
            delayMillis = if (enabled) delayMillis else 0,
            easing = FastOutSlowInEasing
        ),
        label = "auroraEnter"
    )
    val offsetPx = with(LocalDensity.current) { offsetY.toPx() }
    return this.graphicsLayer {
        alpha = progress
        translationY = (1f - progress) * offsetPx
        val s = 0.98f + 0.02f * progress
        scaleX = s
        scaleY = s
    }
}
