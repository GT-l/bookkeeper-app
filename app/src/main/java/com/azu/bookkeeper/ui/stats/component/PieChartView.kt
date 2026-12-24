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
 * 图表配色（v1.7.4 重做：与极光玻璃界面同源的柔和粉彩）。
 *
 * - 旧版 Tailwind 500 高饱和色板在奶油白 + 粉紫极光底上过于跳脱，用户反馈「颜色和软件不搭」；
 *   这一版把色相从极光四团（粉 / 薰衣草 / 薄荷 / 蜜桃）与主色玫瑰粉 #C74372 延伸出来，
 *   统一压到中等饱和度与柔和明度区间，相邻色相拉开，既保证扇区与排行可区分，又不抢界面。
 * - 趋势图语义色对齐 [com.azu.bookkeeper.ui.theme.AuroraPalette] 的支出珊瑚红 / 收入青绿。
 */
object ChartPalette {
    val expenseColor: Int = android.graphics.Color.parseColor("#E0564E")
    val incomeColor: Int = android.graphics.Color.parseColor("#149E83")

    val colors: List<Int> = listOf(
        android.graphics.Color.parseColor("#E88AAE"), // 玫瑰粉（主色同源）
        android.graphics.Color.parseColor("#B39AE8"), // 薰衣草
        android.graphics.Color.parseColor("#7FD3BE"), // 薄荷青
        android.graphics.Color.parseColor("#F4B183"), // 蜜桃橙
        android.graphics.Color.parseColor("#8FB8E8"), // 雾霾蓝
        android.graphics.Color.parseColor("#EFA08F"), // 珊瑚粉
        android.graphics.Color.parseColor("#C9D588"), // 奶油橄榄
        android.graphics.Color.parseColor("#C79AD8"), // 淡紫罗兰
        android.graphics.Color.parseColor("#7EC8D9"), // 湖水青
        android.graphics.Color.parseColor("#F2C87A"), // 柔杏黄
        android.graphics.Color.parseColor("#D99BB8"), // 干玫瑰
        android.graphics.Color.parseColor("#9BB6C9"), // 灰蓝
        android.graphics.Color.parseColor("#B7C89A")  // 鼠尾草绿
    )

    /** 第 index 个分类的颜色（扇区与排行色点 / 占比条共用，避免两处漂移）。 */
    fun colorAt(index: Int): Int = colors[index.mod(colors.size)]
}
