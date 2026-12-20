package com.azu.bookkeeper.ui.stats.component

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * v1.5.9：饼图改为纯 Compose Canvas 绘制。
 *
 * 为什么不再用 MPAndroidChart 的 PieChart：
 * 1. 统计页截图要「饼图 + 排行榜」整卡带背景，而 AndroidView 承载的图表无法被
 *    Compose 的 GraphicsLayer 录制（AndroidView 走真实 View 树，录不到），
 *    旧实现只能单独截图表控件，导出的 PNG 只有一张透明底的饼图；
 * 2. 纯 Compose 绘制后，整块内容能用 [androidx.compose.ui.graphics.rememberGraphicsLayer]
 *    一次录成 Bitmap，配色、留白、背景完全可控。
 *
 * 交互保持不变：点击扇区回调该扇区在入参 [slices] 中的下标（用于下钻到分类明细）。
 */
@Composable
fun PieChartView(
    slices: List<Pair<String, Float>>,
    onSliceClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val total = remember(slices) {
        slices.sumOf { it.second.toDouble() }.takeIf { it > 0.0 } ?: 1.0
    }
    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }

    ComposeCanvas(
        modifier = modifier
            .fillMaxWidth()
            .height(300.dp)
            .pointerInput(slices) {
                detectTapGestures { tap ->
                    if (slices.isEmpty()) return@detectTapGestures
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    val cx = w / 2f
                    val cy = h / 2f
                    val radius = min(w, h) / 2f
                    val dx = tap.x - cx
                    val dy = tap.y - cy
                    if (dx * dx + dy * dy > radius * radius) return@detectTapGestures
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
        if (slices.isNotEmpty()) {
        val radius = min(size.width, size.height) / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        labelPaint.textSize = 11.dp.toPx()
        var startAngle = -90f
        slices.forEachIndexed { index, slice ->
            val fraction = (slice.second.toDouble() / total).toFloat()
            val sweep = fraction * 360f
            if (sweep <= 0f) return@forEachIndexed
            val argb = ChartPalette.colors[index % ChartPalette.colors.size]
            // 扇区之间留一条细缝，高对比色块不糊成一片；极小扇区不缩，避免直接消失。
            val gap = if (sweep > 2.5f) 0.8f else 0f
            drawArc(
                color = Color(argb),
                startAngle = startAngle + gap / 2f,
                sweepAngle = (sweep - gap).coerceAtLeast(0.1f),
                useCenter = true,
                topLeft = Offset(center.x - radius, center.y - radius),
                size = Size(radius * 2f, radius * 2f)
            )
            // 占比 >= 7% 才在扇区内标百分比，小扇区交给下方排行榜。
            if (sweep >= 26f) {
                labelPaint.color = labelColorFor(argb)
                val mid = Math.toRadians((startAngle + sweep / 2f).toDouble())
                val labelRadius = radius * 0.62f
                val x = center.x + (cos(mid) * labelRadius).toFloat()
                val y = center.y + (sin(mid) * labelRadius).toFloat()
                val text = String.format(Locale.CHINA, "%.0f%%", fraction * 100f)
                drawContext.canvas.nativeCanvas.drawText(
                    text,
                    x,
                    y - (labelPaint.ascent() + labelPaint.descent()) / 2f,
                    labelPaint
                )
            }
            startAngle += sweep
        }
        }
    }
}

/** 浅色扇区用深字、深色扇区用白字，保证百分比在任意配色上都读得清。 */
private fun labelColorFor(argb: Int): Int {
    val r = ((argb shr 16) and 0xFF) / 255f
    val g = ((argb shr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val luminance = 0.299f * r + 0.587f * g + 0.114f * b
    return if (luminance > 0.62f) 0xFF3A2A2E.toInt() else android.graphics.Color.WHITE
}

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
 * 图表配色（v1.5.9 重选）。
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
}
