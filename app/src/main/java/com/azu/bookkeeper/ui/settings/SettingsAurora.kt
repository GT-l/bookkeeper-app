package com.azu.bookkeeper.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.azu.bookkeeper.ui.common.SoftCard
import com.azu.bookkeeper.ui.common.auroraEnter
import com.azu.bookkeeper.ui.common.auroraSheen
import com.azu.bookkeeper.ui.theme.AuroraPalette

/**
 * 设置页二级页面的统一极光外观（v1.7.4 重做）。
 *
 * 之前设置页点进去的页面大多是「白卡 + 文本列表 + 裸 Switch」的极简样式，
 * 与首页 / 记一笔 / 统计的极光玻璃风格脱节。这里把页头、分组、开关、提示条
 * 收敛成一套组件，所有二级页面共用，保证视觉和入场动效一致。
 */

/** 极光渐变页头卡：四团极光柔光 + 流光 + 圆形图标底盘。 */
@Composable
fun SettingsHero(
    title: String,
    subtitle: String,
    emoji: String = "✨",
    modifier: Modifier = Modifier
) {
    val dark = isSystemInDarkTheme()
    val ink = if (dark) Color.White else AuroraPalette.Ink
    val inkSoft = if (dark) Color.White.copy(alpha = 0.78f) else AuroraPalette.InkSoft
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        AuroraPalette.BlobPink.copy(alpha = 0.72f),
                        AuroraPalette.BlobLavender.copy(alpha = 0.68f),
                        AuroraPalette.BlobMint.copy(alpha = 0.58f),
                        AuroraPalette.BlobPeach.copy(alpha = 0.66f)
                    )
                )
            )
            .auroraSheen()
            .auroraEnter()
            .padding(horizontal = 18.dp, vertical = 20.dp)
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 8.dp, end = 12.dp)
                .size(72.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(Color.White.copy(alpha = 0.62f), Color.White.copy(alpha = 0f))
                    )
                )
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.58f)),
                contentAlignment = Alignment.Center
            ) {
                Text(text = emoji, fontSize = 25.sp)
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = ink
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = inkSoft,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}

/** 极光分组卡：玻璃卡 + 玫瑰粉竖条标题锚点 + 依次入场。 */
@Composable
fun SettingsGroup(
    title: String,
    subtitle: String? = null,
    delayMillis: Int = 60,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    SoftCard(modifier = modifier.fillMaxWidth().auroraEnter(delayMillis = delayMillis)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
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
                Spacer(modifier = Modifier.width(9.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, start = 13.dp)
                )
            }
            Column(modifier = Modifier.padding(top = 6.dp)) {
                content()
            }
        }
    }
}

/** 极光开关行：整行可点，开关轨道用主题主色，行间细分隔线。 */
@Composable
fun SettingsSwitchRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    desc: String? = null,
    showDivider: Boolean = true
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onChange(!checked) }
                .padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(label, style = MaterialTheme.typography.bodyMedium)
                if (desc != null) {
                    Text(
                        text = desc,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            Switch(
                checked = checked,
                onCheckedChange = onChange,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    checkedThumbColor = Color.White,
                    uncheckedTrackColor = AuroraPalette.InkFaint.copy(alpha = 0.36f),
                    uncheckedThumbColor = Color.White,
                    uncheckedBorderColor = Color.Transparent
                )
            )
        }
        if (showDivider) {
            HorizontalDivider(
                thickness = 1.dp,
                color = if (isSystemInDarkTheme()) {
                    Color.White.copy(alpha = 0.08f)
                } else {
                    AuroraPalette.InkFaint.copy(alpha = 0.20f)
                }
            )
        }
    }
}

/** 页尾提示条：轻玻璃胶囊，不再是一句裸灰字。 */
@Composable
fun SettingsTipCard(
    text: String,
    modifier: Modifier = Modifier
) {
    SoftCard(
        flat = true,
        tint = AuroraPalette.BlobPeach.copy(alpha = 0.30f),
        modifier = modifier.fillMaxWidth().auroraEnter(delayMillis = 140)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (isSystemInDarkTheme()) Color.White.copy(alpha = 0.85f) else AuroraPalette.InkSoft,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
        )
    }
}
