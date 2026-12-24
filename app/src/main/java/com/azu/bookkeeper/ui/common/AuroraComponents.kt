package com.azu.bookkeeper.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 极光选择胶囊（方案 E 落地）：替代 Material [androidx.compose.material3.FilterChip] 的选中态。
 *
 * - 选中：主色 → 次色横向渐变底 + 白字 + 弹一下（1.06 回弹）；
 * - 未选：半透明白 / 深色半透底 + 浅描边 + 次级文字；
 * - 颜色 220ms 过渡，选中态切换不会硬跳。
 * 用于记一笔的「类型」「分类」等需要一眼看出当前选择的分段选择。
 */
@Composable
fun AuroraSelectPill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    maxLines: Int = 1
) {
    val dark = isSystemInDarkTheme()
    val enabled = rememberAuroraEnabled()
    val shape = RoundedCornerShape(50)
    val bounce = rememberBounceScale(selected, enabled = enabled, peak = 1.06f)
    val restScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0.97f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 600f),
        label = "pillScale"
    )
    val bg by animateColorAsState(
        targetValue = if (dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.62f),
        animationSpec = tween(220),
        label = "pillBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) {
            Color.White
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(220),
        label = "pillFg"
    )
    val edge by animateColorAsState(
        targetValue = if (dark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.82f),
        animationSpec = tween(220),
        label = "pillEdge"
    )

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = restScale * bounce
                scaleY = restScale * bounce
            }
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.background(
                        Brush.horizontalGradient(
                            listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
                        ),
                        shape
                    )
                } else {
                    Modifier.background(bg, shape).border(1.dp, edge, shape)
                }
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis
        )
    }
}
