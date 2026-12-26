package com.azu.bookkeeper.ui.debug

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.azu.bookkeeper.core.BootTrace
import com.azu.bookkeeper.core.CaptureLog
import com.azu.bookkeeper.core.CrashLog
import com.azu.bookkeeper.core.SelfCheckGuard
import com.azu.bookkeeper.core.AppLockPolicy
import com.azu.bookkeeper.data.local.datastore.SettingsDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 零依赖崩溃 / 日志查看页。
 *
 * 设计原则（重要）：这个页面**故意**不用 Compose、不用 Hilt、不碰截屏/OCR/数据库，
 * 只用最原始的 Activity + TextView。原因是自检页一旦因为依赖图、Compose 或 native
 * 问题崩掉，用户就彻底看不到任何信息；这里必须保证「只要能打开 App，就能打开它」。
 *
 * 显示内容：设备信息 → 最近一次崩溃栈 → 崩溃探针（最后执行到哪）→ 识屏日志。
 * 一键复制后可直接粘贴发给开发者定位。
 */
class CaptureLogActivity : Activity() {

    private lateinit var body: TextView
    private val scope = MainScope()
    private var request: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BootTrace.step("PAGE", "打开日志页")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(16), dp(12), dp(12))
        }

        val title = TextView(this).apply {
            text = "识屏诊断 · 日志查看"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.START
        }
        root.addView(title)

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(10))
        }
        toolbar.addView(button("复制全部") { render(copy = true) })
        toolbar.addView(button("刷新") { render() })
        toolbar.addView(button("清空") { clearAll() })
        // E3：识屏日志开关，关闭时二次确认（关闭会删除已有日志）
        toolbar.addView(button(if (CaptureLog.isEnabled()) "日志：开" else "日志：关") {
            toggleLogSwitch()
        })
        toolbar.addView(button("返回") { finish() })
        root.addView(toolbar)

        val scroll = ScrollView(this)
        body = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextIsSelectable(true)
            setPadding(0, dp(8), 0, dp(24))
        }
        scroll.addView(
            body,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        render()
    }

    override fun onStop() {
        request?.cancel()
        body.text = ""
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** 查看和复制均先核实应用锁，读取失败时不解密、不复制。 */
    private fun render(copy: Boolean = false) {
        request?.cancel()
        body.text = "正在读取诊断信息…"
        request = scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    val store = SettingsDataStore(applicationContext)
                    val enabled = store.appLockEnabled.first()
                    val last = if (enabled) store.lastUnlockAt.first() else 0L
                    if (AppLockPolicy.permits(enabled, last, System.currentTimeMillis())) buildAll() else null
                }
                if (text == null) {
                    body.text = "应用已锁定，请先解锁后再查看日志"
                    return@launch
                }
                body.text = text
                if (copy) copyToClipboard(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                body.text = "无法读取诊断信息，请稍后重试"
            }
        }
    }

    /** E3：与 CaptureLog.isEnabled() 双向同步；关闭需二次确认，取消不改变状态。 */
    private fun toggleLogSwitch() {
        if (!CaptureLog.isEnabled()) {
            CaptureLog.setEnabled(this, true)
            Toast.makeText(this, "识屏日志已开启", Toast.LENGTH_SHORT).show()
            recreate()
            return
        }
        showAuroraConfirmDialog("关闭识屏日志", "关闭后将删除已有日志", "确认关闭") {
            CaptureLog.setEnabled(this, false)
            Toast.makeText(this, "已关闭并删除日志", Toast.LENGTH_SHORT).show()
            recreate()
        }
    }

    /** 纯 framework 实现极光玻璃弹窗，保持本页零 Compose / 零 Hilt 依赖。 */
    private fun showAuroraConfirmDialog(
        title: String,
        message: String,
        confirmText: String,
        onConfirm: () -> Unit
    ) {
        val d = resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        val card = android.widget.FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FAF6FB"))
                cornerRadius = 28f * d
                setStroke(dp(1f), Color.WHITE)
            }
        }
        // 顶部极光晕染叠加在卡片上，不额外增加弹窗高度
        card.addView(android.view.View(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54f), Gravity.TOP
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.parseColor("#FFC4D8"), Color.parseColor("#D6C6FF"),
                    Color.parseColor("#AEEADE"), Color.parseColor("#FFD9BB")
                )
            ).apply {
                cornerRadii = floatArrayOf(28f * d, 28f * d, 28f * d, 28f * d, 0f, 0f, 0f, 0f)
                alpha = 210
            }
        })
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(content)
        val bodyPad = dp(20f)
        content.addView(TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#463A43"))
            textSize = 17f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(bodyPad, dp(14f), bodyPad, dp(6f))
        })
        content.addView(TextView(this).apply {
            text = message
            setTextColor(Color.parseColor("#8B7A87"))
            textSize = 13.5f
            setPadding(bodyPad, 0, bodyPad, dp(16f))
        })
        fun pill(label: String, primary: Boolean, click: () -> Unit) = TextView(this).apply {
            text = label
            isSingleLine = true
            maxLines = 1
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(if (primary) Color.WHITE else Color.parseColor("#C74372"))
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            background = GradientDrawable().apply {
                cornerRadius = 28f * d
                if (primary) {
                    colors = intArrayOf(Color.parseColor("#C74372"), Color.parseColor("#E88AAE"))
                    orientation = GradientDrawable.Orientation.LEFT_RIGHT
                } else {
                    setColor(Color.parseColor("#FCEEF4"))
                    setStroke(dp(1.5f), Color.parseColor("#E8B8CE"))
                }
            }
            setOnClickListener { click() }
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(bodyPad, 0, bodyPad, dp(6f))
        }
        val dialog = Dialog(this).apply {
            setContentView(card)
            window?.apply {
                setDimAmount(0.46f)
                attributes = attributes.apply {
                    width = (resources.displayMetrics.widthPixels * 0.88f).toInt()
                }
            }
        }
        actions.addView(pill("取消", false) { dialog.dismiss() })
        actions.addView(pill(confirmText, true) {
            dialog.dismiss()
            onConfirm()
        })
        content.addView(actions)
        dialog.show()
    }

    /** 拼装完整诊断文本；任何一段失败都只影响该段，不影响整页。 */
    private fun buildAll(): String {
        val sb = StringBuilder()
        sb.appendLine("=== 设备 ===")
        sb.appendLine("机型：${Build.MANUFACTURER} ${Build.MODEL}")
        sb.appendLine("Android：${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())}")
        sb.appendLine()

        sb.appendLine("=== 最近一次崩溃（Java 栈）===")
        sb.appendLine(CrashLog.last(this) ?: "（无记录：可能是 native 崩溃或被系统直接杀进程，看下面探针最后一行）")
        sb.appendLine()

        sb.appendLine("=== 崩溃探针（最后一行＝崩溃前最后执行到的步骤）===")
        sb.appendLine(BootTrace.dump(this, 200))
        sb.appendLine()

        sb.appendLine("=== 上次自检中断步骤 ===")
        sb.appendLine(SelfCheckGuard.lastInterruptedStep(this) ?: "（无：上次自检正常结束）")
        sb.appendLine()

        sb.appendLine("=== 识屏日志（主体）===")
        sb.appendLine(CaptureLog.export(this, 600))
        return sb.toString()
    }

    private fun copyToClipboard(text: String) {
        runCatching {
            val clipboard = getSystemService(ClipboardManager::class.java) ?: error("clipboard unavailable")
            val clip = ClipData.newPlainText("识屏诊断", text)
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            clipboard.setPrimaryClip(clip)
            Toast.makeText(this, "已复制全部（${text.length} 字），直接粘贴发送", Toast.LENGTH_LONG).show()
        }.onFailure {
            Toast.makeText(this, "复制失败：${it.javaClass.simpleName}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearAll() {
        runCatching {
            CrashLog.clear(this)
            BootTrace.clear(this)
            SelfCheckGuard.clear(this)
            CaptureLog.clear(this)
        }
        Toast.makeText(this, "已清空全部记录（日志开关状态保留）", Toast.LENGTH_SHORT).show()
        BootTrace.step("PAGE", "清空记录")
        render()
    }

    private fun button(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            setText(text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener { runCatching { onClick() } }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = dp(4) }
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
