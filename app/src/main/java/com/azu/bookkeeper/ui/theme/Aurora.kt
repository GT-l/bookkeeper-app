package com.azu.bookkeeper.ui.theme

import android.content.Context
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 极光玻璃（方案 B）设计令牌。
 *
 * 视觉稿见 `deliverables/visualization-concepts/b-aurora.html` 与 `all-screens.html`：
 * - 背景：奶油白 → 淡粉 → 淡紫的斜向渐变，上面漂 4 团极光色（粉 / 薰衣草 / 薄荷 / 蜜桃）；
 * - 卡片：白到半透的玻璃渐变 + 1dp 高光描边，阴影带一点主色调；
 * - 语义色沿用记账习惯：支出珊瑚红 `#E0564E`、收入青绿 `#149E83`。
 *
 * 这套令牌只服务新视觉层，不替换旧的 `Color.kt` 语义变量，避免影响已冻结的识屏/通知配色。
 */
object AuroraPalette {
    val Ink = Color(0xFF463A43)
    val InkSoft = Color(0xFF8B7A87)
    val InkFaint = Color(0xFFB5A6B0)

    val Expense = Color(0xFFE0564E)
    val Income = Color(0xFF149E83)

    val BlobPink = Color(0xFFFFC4D8)
    val BlobLavender = Color(0xFFD6C6FF)
    val BlobMint = Color(0xFFAEEADE)
    val BlobPeach = Color(0xFFFFD9BB)

    /** 浅色底三段渐变：奶油白 → 淡粉 → 淡紫。 */
    val LightBgTop = Color(0xFFFFFAF6)
    val LightBgMid = Color(0xFFFFF2F0)
    val LightBgBottom = Color(0xFFF6F0FF)

    /** 深色底：不再用极亮粉彩，改深紫灰 + 低透明极光。 */
    val DarkBgTop = Color(0xFF241F2B)
    val DarkBgMid = Color(0xFF2B2433)
    val DarkBgBottom = Color(0xFF30284A)

    /** 极光动效默认参数（毫秒），与原型一致。 */
    const val DRIFT_PINK_MS = 13_000
    const val DRIFT_LAVENDER_MS = 16_000
    const val DRIFT_MINT_MS = 18_000
    const val DRIFT_PEACH_MS = 14_000
    const val SHEEN_MS = 5_600
    const val COUNT_UP_MS = 520
    const val GROW_MS = 720
    const val RING_MS = 900
}

/**
 * 「极光动效」开关与全局效果状态。
 *
 * 设置页可一键关掉（低端机 / 省电偏好）：关闭后背景退化为静态奶油渐变，
 * 数字滚动、环形扫描、流光都直接落在终态，不再起任何无限动画。
 * 用 SharedPreferences 存（一个布尔值，没必要走 DataStore），StateFlow 让已打开页面即时响应。
 */
object AuroraEffects {
    private const val PREFS = "aurora_effects"
    private const val KEY_ENABLED = "enabled"

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    @Volatile
    private var loaded = false

    /** 首次读取磁盘开关；组合阶段调用，幂等。 */
    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val app = context.applicationContext
            val value = runCatching {
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)
            }.getOrDefault(true)
            _enabled.value = value
            loaded = true
        }
    }

    fun isEnabled(context: Context): Boolean {
        ensureLoaded(context)
        return _enabled.value
    }

    fun setEnabled(context: Context, value: Boolean) {
        val app = context.applicationContext
        runCatching {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, value)
                .apply()
        }
        loaded = true
        _enabled.value = value
    }
}
