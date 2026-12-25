package com.azu.bookkeeper.ui.common

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.azu.bookkeeper.ui.theme.AuroraEffects
import com.azu.bookkeeper.ui.theme.AuroraPalette
import com.azu.bookkeeper.ui.theme.Primary

/**
 * 全局极光玻璃背景（方案 B 落地）。
 *
 * 浅色：奶油白 → 淡粉 → 淡紫的竖向渐变，上面漂 4 团极光（粉 / 薰衣草 / 薄荷 / 蜜桃），
 * 每团 13~18s 往返缓动缩放漂移，外加 4 颗白色浮尘缓缓上浮。
 * 深色：深紫灰三段底 + 低透明极光，避免亮粉彩色在暗底上刺眼。
 *
 * 用「径向渐变到透明」代替高斯模糊：低版本（API 26~30）没有 RenderEffect，
 * 模糊半径大的图层在这类机器上反而拖累滚动，径向渐变边缘足够软且开销恒定。
 *
 * 设置页可关掉「极光动效」：关闭后只留静态渐变底 + 静态低透明色块，不启动任何无限动画。
 */
@Composable
fun CuteBackdrop(
    modifier: Modifier = Modifier,
    dark: Boolean = false
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AuroraEffects.ensureLoaded(context) }
    val animated by AuroraEffects.enabled.collectAsState()
    val palette = if (dark) {
        listOf(
            AuroraPalette.DarkBgTop,
            AuroraPalette.DarkBgMid,
            AuroraPalette.DarkBgBottom
        )
    } else {
        listOf(
            AuroraPalette.LightBgTop,
            AuroraPalette.LightBgMid,
            AuroraPalette.LightBgBottom
        )
    }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(palette))
        )
        if (animated) {
            AuroraDriftLayer(w = w, h = h, dark = dark)
        } else {
            // 静态降级：保留 4 团极光的颜色氛围，但不漂移、不缩放
            StaticBlobs(w = w, h = h, dark = dark)
        }
    }
}

/** 动态层：4 团极光 + 4 颗浮尘，全部只改 graphicsLayer，不触发重组。 */
@Composable
private fun AuroraDriftLayer(w: Dp, h: Dp, dark: Boolean) {
    val transition = rememberInfiniteTransition(label = "aurora")
    // 注意：保留 State<Float>（不要 by 解包成 Float）——只在 graphicsLayer 里读 .value，
    // 这样每帧只刷新绘制层属性，不会让整层 AuroraDriftLayer 重组。
    val pink = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(AuroraPalette.DRIFT_PINK_MS, easing = LinearEasing),
            RepeatMode.Reverse
        ),
        label = "auroraPink"
    )
    val lavender = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(AuroraPalette.DRIFT_LAVENDER_MS, easing = LinearEasing),
            RepeatMode.Reverse
        ),
        label = "auroraLavender"
    )
    val mint = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(AuroraPalette.DRIFT_MINT_MS, easing = LinearEasing),
            RepeatMode.Reverse
        ),
        label = "auroraMint"
    )
    val peach = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(AuroraPalette.DRIFT_PEACH_MS, easing = LinearEasing),
            RepeatMode.Reverse
        ),
        label = "auroraPeach"
    )

    // 1 粉：左上偏中，向右下漂 60 / 40dp，放大 15%
    AuroraBlob(
        color = AuroraPalette.BlobPink,
        size = 280.dp,
        x = (-40).dp,
        y = h * 0.03f,
        dx = 60.dp,
        dy = 40.dp,
        peakScale = 1.15f,
        progress = pink,
        dark = dark
    )
    // 2 薰衣草：右上，向左下漂 50 / 60dp，放大 12%
    AuroraBlob(
        color = AuroraPalette.BlobLavender,
        size = 260.dp,
        x = w - 200.dp,
        y = h * 0.14f,
        dx = (-50).dp,
        dy = 60.dp,
        peakScale = 1.12f,
        progress = lavender,
        dark = dark
    )
    // 3 薄荷：中部偏左，向右上漂 40 / -50dp，放大 18%
    AuroraBlob(
        color = AuroraPalette.BlobMint,
        size = 300.dp,
        x = 70.dp,
        y = h * 0.48f,
        dx = 40.dp,
        dy = (-50).dp,
        peakScale = 1.18f,
        progress = mint,
        dark = dark
    )
    // 4 蜜桃：右下，向左上漂 50 / 60dp，放大 12%
    AuroraBlob(
        color = AuroraPalette.BlobPeach,
        size = 240.dp,
        x = w - 200.dp,
        y = h - 240.dp,
        dx = (-50).dp,
        dy = (-60).dp,
        peakScale = 1.12f,
        progress = peach,
        dark = dark
    )

    // 浮尘：4 颗小白点上浮再回落，错开周期避免同步
    AuroraMote(x = 34.dp, y = h * 0.15f, size = 10.dp, drift = (-18).dp, progress = pink)
    AuroraMote(x = w - 60.dp, y = h * 0.23f, size = 6.dp, drift = (-16).dp, progress = lavender)
    AuroraMote(x = w - 90.dp, y = h * 0.55f, size = 8.dp, drift = (-18).dp, progress = mint)
    AuroraMote(x = 60.dp, y = h * 0.62f, size = 5.dp, drift = (-14).dp, progress = peach)
}

/**
 * 一团极光：圆形径向渐变（中心 88% → 42% → 0% 透明），
 * 位置 / 缩放完全在 graphicsLayer 里算，progress 变化只刷新绘制层。
 */
@Composable
private fun AuroraBlob(
    color: Color,
    size: Dp,
    x: Dp,
    y: Dp,
    dx: Dp,
    dy: Dp,
    peakScale: Float,
    progress: State<Float>,
    dark: Boolean
) {
    val brush = remember(color, dark) {
        val core = if (dark) 0.22f else 0.88f
        val mid = if (dark) 0.10f else 0.42f
        Brush.radialGradient(
            colors = listOf(
                color.copy(alpha = core),
                color.copy(alpha = mid),
                color.copy(alpha = 0f)
            )
        )
    }
    Box(
        Modifier
            .offset(x = x, y = y)
            .size(size)
            .graphicsLayer {
                val p = progress.value
                translationX = dx.toPx() * p
                translationY = dy.toPx() * p
                val s = 1f + (peakScale - 1f) * p
                scaleX = s
                scaleY = s
            }
            .background(brush, CircleShape)
    )
}

/** 一颗上浮的白色浮尘。 */
@Composable
private fun AuroraMote(
    x: Dp,
    y: Dp,
    size: Dp,
    drift: Dp,
    progress: State<Float>
) {
    Box(
        Modifier
            .offset(x = x, y = y)
            .size(size)
            .graphicsLayer {
                val p = progress.value
                translationY = drift.toPx() * p
                alpha = 0.25f + 0.45f * p
            }
            .background(Color.White, CircleShape)
    )
}

/** 关闭动效时的静态极光色块（无动画）。 */
@Composable
private fun StaticBlobs(w: Dp, h: Dp, dark: Boolean) {
    val alphaScale = if (dark) 0.5f else 1f
    StaticBlob(AuroraPalette.BlobPink, 280.dp, (-40).dp, h * 0.03f, alphaScale)
    StaticBlob(AuroraPalette.BlobLavender, 260.dp, w - 200.dp, h * 0.14f, alphaScale)
    StaticBlob(AuroraPalette.BlobMint, 300.dp, 70.dp, h * 0.48f, alphaScale)
    StaticBlob(AuroraPalette.BlobPeach, 240.dp, w - 200.dp, h - 240.dp, alphaScale)
}

@Composable
private fun StaticBlob(color: Color, size: Dp, x: Dp, y: Dp, alphaScale: Float) {
    // 浓度对齐动态极光团（core 0.88 / mid 0.42）：关动效只停漂移，不把极光底色一起调淡
    val core = 0.88f * alphaScale
    val mid = 0.42f * alphaScale
    Box(
        Modifier
            .offset(x = x, y = y)
            .size(size)
            .background(
                Brush.radialGradient(
                    listOf(
                        color.copy(alpha = core),
                        color.copy(alpha = mid),
                        color.copy(alpha = 0f)
                    )
                ),
                CircleShape
            )
    )
}

/** 小标题旁的装饰爱心，给分区标题、空态、按钮加一点可爱感。 */
@Composable
fun CuteHeart(modifier: Modifier = Modifier, size: Dp = 16.dp) {
    val fontSize = with(LocalDensity.current) { size.toSp() }
    Text(text = "♥", color = Primary, fontSize = fontSize, modifier = modifier)
}

/** 顶部对齐辅助：让极光背景铺满但不吃点击。 */
@Composable
fun CuteScreenBackground(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        CuteBackdrop(Modifier.align(Alignment.TopStart))
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) { content() }
    }
}
