package com.azu.bookkeeper.ui.stats.component

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.azu.bookkeeper.ui.common.rememberAuroraEnabled
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v1.6.0：环形图（Donut）替代旧版实心饼图。
 *
 * 旧版的问题（用户反馈「太丑、信息不直观」）：
 * - 实心饼图中间一大块纯色，没有总额锚点，看不出「总共花了多少」；
 * - 扇区里只标百分比、没有分类名，颜色和下方排行也对不上；
 * - 排行条统一用主题红，看不出哪一段对应饼图哪一块。
 *
 * 现在：
 * - 环形图 + 圆心直接显示总额 / 笔数（用 Compose Text 叠在画布上，截图同样能录到）；
 * - 扇区之间留细缝、底部有浅色轨道，扇区配色与排行行的色点 / 占比条严格同源；
 * - 点击扇区仍按角度回调下标（下钻分类明细）。
 */
@Composable
fun PieChartView(
    slices: List<Pair<String, Float>>,
    onSliceClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    centerTitle: String = "",
    centerAmount: String = "",
    centerCaption: String = ""
) {
    val total = remember(slices) {
        slices.sumOf { it.second.toDouble() }.takeIf { it > 0.0 } ?: 1.0
    }
    val trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    // v1.7.0：入场扫过 —— 从 12 点方向顺时针 900ms 画出整圈扇区；关闭极光动效时直接满圈
    val sweepEnabled = rememberAuroraEnabled()
    var sweepEntered by remember { mutableStateOf(false) }
    LaunchedEffect(slices) { sweepEntered = true }
    val sweepProgress by animateFloatAsState(
        targetValue = if (sweepEnabled && !sweepEntered) 0f else 1f,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "pieSweep"
    )

    Box(
        modifier = modifier.fillMaxWidth().height(232.dp),
        contentAlignment = Alignment.Center
    ) {
        ComposeCanvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(slices) {
                    detectTapGestures { tap ->
                        if (slices.isEmpty()) return@detectTapGestures
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val cx = w / 2f
                        val cy = h / 2f
                        val strokePx = RING_WIDTH.toPx()
                        val ringRadius = (min(w, h) - strokePx) / 2f
                        val dx = tap.x - cx
                        val dy = tap.y - cy
                        val dist = sqrt(dx * dx + dy * dy)
                        // 只有点在圆环上才算，点圆心 / 空白不触发
                        if (dist < ringRadius - strokePx * 0.9f || dist > ringRadius + strokePx) {
                            return@detectTapGestures
                        }
                        // 从 12 点方向顺时针展开（与绘制时 -90° 起笔保持一致）
                        val deg = ((Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())) + 450.0) % 360.0).toFloat()
                        var acc = 0f
                        for (i in slices.indices) {
                            val sweep = (slices[i].second.toDouble() / total * 360.0).toFloat()
                            if (deg >= acc && deg < acc + sweep) {
                                onSliceClick(i)
                                return@detectTapGestures
                            }
                            acc += sweep
                        }
                    }
                }
        ) {
            if (slices.isEmpty()) return@ComposeCanvas
            val strokePx = RING_WIDTH.toPx()
            val radius = (min(size.width, size.height) - strokePx) / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            // 浅色底轨：即使只有一类也能看出这是环形图
            drawCircle(
                color = trackColor,
                radius = radius,
                center = center,
                style = Stroke(width = strokePx)
            )
            var startAngle = -90f
            slices.forEachIndexed { index, slice ->
                val fraction = (slice.second.toDouble() / total).toFloat()
                val sweep = fraction * 360f
                if (sweep <= 0f) return@forEachIndexed
                val shownSweep = sweep * sweepProgress
                if (shownSweep > 0.01f) {
                    val color = Color(ChartPalette.colorAt(index))
                    // 扇区之间留一条细缝，避免相邻色糊成一片；极小扇区不缩，防止直接消失。
                    val gap = if (shownSweep > 6f) 1.8f else 0f
                    drawArc(
                        color = color,
                        startAngle = startAngle + gap / 2f,
                        sweepAngle = (shownSweep - gap).coerceAtLeast(0.6f),
                        useCenter = false,
                        topLeft = Offset(center.x - radius, center.y - radius),
                        size = Size(radius * 2f, radius * 2f),
                        style = Stroke(width = strokePx, cap = StrokeCap.Butt)
                    )
                }
                startAngle += sweep
            }
        }
        // 圆心信息：总额 / 总收入 + 笔数
        if (centerTitle.isNotBlank() || centerAmount.isNotBlank() || centerCaption.isNotBlank()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth(0.56f)
            ) {
                if (centerTitle.isNotBlank()) {
                    Text(
                        text = centerTitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (centerAmount.isNotBlank()) {
                    Text(
                        text = centerAmount,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (centerCaption.isNotBlank()) {
                    Text(
                        text = centerCaption,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private val RING_WIDTH = 24.dp

/** 趋势图（MPAndroidChart）截图用：把 AndroidView 直接画进带透明底的 Bitmap。 */
internal fun captureChart(view: android.view.View): Bitmap {
    val bitmap = Bitmap.createBitmap(
        view.width.coerceAtLeast(1),
        view.height.coerceAtLeast(1),
        Bitmap.Config.ARGB_8888
    )
    val canvas = Canvas(bitmap)
    view.draw(canvas)
    return bitmap
}

/**
 * 图表配色（v1.5.9 重选，v1.6.0 增加 colorAt 统一入口）。
 *
 * - 趋势图语义色保留中国记账习惯：支出红、收入绿，但改成更柔和的珊瑚红 / 青绿，
 *   与主题的草莓粉主色不打架。
 * - 饼图分类色取自 Tailwind CSS v3 官方调色板的 500 档（rose / indigo / teal / amber /
 *   fuchsia / sky / orange / violet / emerald / cyan / pink / blue / lime），
 *   首色 rose-500 与主色 #C74372 同属玫红家族；相邻扇区色相拉开，在奶油白底上干净现代。
 */
object ChartPalette {
    val expenseColor: Int = android.graphics.Color.parseColor("#E4584C")
    val incomeColor: Int = android.graphics.Color.parseColor("#1C9C7D")

    val colors: List<Int> = listOf(
        android.graphics.Color.parseColor("#F43F5E"), // rose-500
        android.graphics.Color.parseColor("#6366F1"), // indigo-500
        android.graphics.Color.parseColor("#14B8A6"), // teal-500
        android.graphics.Color.parseColor("#F59E0B"), // amber-500
        android.graphics.Color.parseColor("#D946EF"), // fuchsia-500
        android.graphics.Color.parseColor("#0EA5E9"), // sky-500
        android.graphics.Color.parseColor("#F97316"), // orange-500
        android.graphics.Color.parseColor("#8B5CF6"), // violet-500
        android.graphics.Color.parseColor("#10B981"), // emerald-500
        android.graphics.Color.parseColor("#06B6D4"), // cyan-500
        android.graphics.Color.parseColor("#EC4899"), // pink-500
        android.graphics.Color.parseColor("#3B82F6"), // blue-500
        android.graphics.Color.parseColor("#84CC16")  // lime-500
    )

    /** 第 index 个分类的颜色（扇区与排行色点 / 占比条共用，避免两处漂移）。 */
    fun colorAt(index: Int): Int = colors[index.mod(colors.size)]
}
