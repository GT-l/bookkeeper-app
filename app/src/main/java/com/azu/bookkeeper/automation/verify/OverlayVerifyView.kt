package com.azu.bookkeeper.automation.verify

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.azu.bookkeeper.R
import com.azu.bookkeeper.automation.service.PaymentAccessibilityService
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.domain.model.CaptureCandidate
import com.azu.bookkeeper.ui.theme.AuroraEffects
import com.azu.bookkeeper.ui.theme.DarkOnSurface
import com.azu.bookkeeper.ui.theme.DarkOutline
import com.azu.bookkeeper.ui.theme.DarkSurface
import com.azu.bookkeeper.ui.theme.LightOnSurface
import com.azu.bookkeeper.ui.theme.LightOutline
import com.azu.bookkeeper.ui.theme.Primary
import com.azu.bookkeeper.ui.theme.PrimaryDark
import com.azu.bookkeeper.ui.theme.PrimaryLight
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 屏幕底部轻卡片（v1.3.4 奶油风重做）：**所有识屏反馈的唯一出口**。
 *
 * 三种形态：
 * 1. [showSuccess]  高置信度已自动入账 → 「记下啦 · ¥xx」+ 暖心短句，3 秒自动消失；
 * 2. [showInfo]     确定重复已跳过等纯提示 → 3 秒自动消失，无按钮；
 * 3. [showConfirm]  低置信度 / 疑似重复 → 「要记下这一笔吗？」+ 记一笔 / 这次不记，7 秒自动收起。
 *
 * v1.3.4 视觉：仿咔皮记账的治愈奶油风——奶油白底、大圆角、同款小猪存钱罐 IP 形象、
 * 草莓粉金额、胶囊按钮。关键约束不变：
 * - 优先 `TYPE_ACCESSIBILITY_OVERLAY`：无障碍服务绑定的窗口**不需要悬浮窗权限**；
 * - 所有 addView / removeView 切主线程；
 * - 自动消失，不再常驻遮挡，也不再拉起 Activity / 前台 Dialog。
 */
@Singleton
class OverlayVerifyView @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentView: View? = null
    private var dismissRunnable: Runnable? = null

    /** 有活跃的无障碍服务 → 不需要悬浮窗权限也能弹；否则要求已授予 SYSTEM_ALERT_WINDOW。 */
    fun canShow(): Boolean =
        PaymentAccessibilityService.current() != null || canDrawOverlay()

    private fun canDrawOverlay(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            android.provider.Settings.canDrawOverlays(context)

    private fun isDark(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return uiMode == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    /** 校对链原有入口：低置信度候选的底部确认卡片。 */
    fun show(
        candidate: CaptureCandidate,
        onConfirm: () -> Unit,
        onDiscard: () -> Unit,
        onMisrecord: (() -> Unit)? = null
    ): Boolean =
        showConfirm(
            title = "要记下这一笔吗？",
            detail = "${candidate.amountFen?.let { Money.format(it) }.orEmpty()} ${candidate.merchant}".trim(),
            confirmLabel = "记一笔",
            editLabel = null,
            // v1.4.3：还没入账也能标「记错了」，只回灌负反馈、不删单
            misrecordLabel = if (onMisrecord != null) "记错了" else null,
            onConfirm = onConfirm,
            onMisrecord = { onMisrecord?.invoke() },
            onDiscard = onDiscard,
            note = "点一下就记好啦"
        )

    /**
     * 自动入账成功：轻提示。
     *
     * v1.4.2：新增「记错了」按钮。用户不必进 App 翻账本删单——点一下就删除这笔账单，
     * 并把「哪个页面记错了」回灌为负反馈样本，供自适应判定收敛该页面的识别策略。
     * 不传 [onMisrecord] 时保持旧行为（纯提示、无按钮、3 秒消失）。
     */
    fun showSuccess(
        amountFen: Long,
        remark: String,
        onMisrecord: (() -> Unit)? = null,
        onEdit: (() -> Unit)? = null
    ): Boolean = showConfirm(
        title = "记下啦 ${Money.format(amountFen)}",
        detail = remark.ifBlank { "账单已存入账本" },
        note = if (onMisrecord != null || onEdit != null) "记错或要改，点下面就行～" else "今天也有认真记账哦～",
        confirmLabel = "",   // 不设主按钮，避免把「记错了」做成醒目的绿色主操作
        editLabel = if (onEdit != null) "改一下" else null,
        onConfirm = {},
        onEdit = { onEdit?.invoke() },
        // v1.5.1：「记错了」走独立次要按钮，点开逐行标注界面
        misrecordLabel = if (onMisrecord != null) "记错了" else null,
        onMisrecord = { onMisrecord?.invoke() },
        onDiscard = {},
        // v1.5.2：成功卡的这个按钮只是「收到」，不是「忽略这次记账」——文案必须说人话
        discardLabel = "知道了",
        autoDismissMs = if (onMisrecord != null || onEdit != null) CORRECTION_VISIBLE_MS else SUCCESS_VISIBLE_MS,
        // v1.7.0：成功卡带一点庆祝——卡片回弹入场 + 勾徽章粒子放射
        celebrate = true
    )

    /** 纯提示（已跳过重复、已忽略等）：3 秒消失。 */
    fun showInfo(
        title: String,
        detail: String,
        note: String = "稍等就好啦",
        autoDismissMs: Long = INFO_VISIBLE_MS
    ): Boolean = showConfirm(
        title = title,
        detail = detail,
        note = note,
        confirmLabel = "",   // 空标签 → 不生成任何操作按钮
        editLabel = null,
        onConfirm = {},
        onDiscard = {},
        autoDismissMs = autoDismissMs
    )

    /** 通用底部卡片；[confirmLabel] 为空时纯展示。 */
    fun showConfirm(
        title: String,
        detail: String,
        confirmLabel: String = "记账",
        editLabel: String? = "修改",
        /** v1.4.3：确认卡片上的「记错了」次要按钮；为空则不渲染。 */
        misrecordLabel: String? = null,
        onConfirm: () -> Unit,
        onEdit: () -> Unit = {},
        onMisrecord: () -> Unit = {},
        onDiscard: () -> Unit = {},
        note: String = "",
        /** v1.5.2：弃用歧义的「忽略」，默认明确为「这次不记」。 */
        discardLabel: String = "这次不记",
        autoDismissMs: Long = CONFIRM_VISIBLE_MS,
        /** v1.7.0：成功态庆祝动效（卡片 overshoot 回弹 + 粒子放射）；关掉极光动效时仍保持轻量入场。 */
        celebrate: Boolean = false
    ): Boolean {
        if (!canShow()) return false
        val latch = CountDownLatch(1)
        val result = booleanArrayOf(false)
        runOnMain {
            try {
                dismissInternal()
                val host = PaymentAccessibilityService.current() ?: context
                val density = host.resources.displayMetrics.density
                val dp = { value: Int -> (value * density).toInt() }
                val dark = isDark(host)
                // 奶油风：浅色走「奶白 → 淡粉」渐变，深色保留深紫灰，确保对比度
                val textColor = (if (dark) DarkOnSurface else LightOnSurface).toArgb()
                val accent = (if (dark) PrimaryLight else Primary).toArgb()
                val amountColor = (if (dark) PrimaryLight else PrimaryDark).toArgb()
                val border = (if (dark) DarkOutline else LightOutline).toArgb()
                val noteColor = if (dark) Color.rgb(0xB8, 0xAE, 0xC4) else Color.rgb(0x9A, 0x86, 0x90)

                // 外层只负责左右留白，真正卡片是里面的大圆角奶油容器
                val container = LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, dp(12), dp(8))
                    clipChildren = false
                    clipToPadding = false
                }
                val card = LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    // 奶油渐变：上浅下粉，比纯色更软更「可可爱爱」
                    background = GradientDrawable().apply {
                        orientation = GradientDrawable.Orientation.TOP_BOTTOM
                        colors = if (dark) {
                            intArrayOf(DarkSurface.toArgb(), Color.rgb(0x3A, 0x30, 0x42))
                        } else {
                            intArrayOf(Color.rgb(0xFF, 0xFC, 0xF8), Color.rgb(0xFF, 0xEF, 0xF3))
                        }
                        cornerRadius = dp(30).toFloat()
                        setStroke(dp(1), border)
                    }
                    elevation = dp(16).toFloat()
                    setPadding(dp(18), dp(18), dp(18), dp(18))
                }

                // 头部：圆形奶油粉托 + 同款小猪存钱罐 IP + 标题 / 暖心短句
                val header = LinearLayout(host).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val avatar = FrameLayout(host).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (dark) Color.rgb(0x4A, 0x3A, 0x48) else Color.rgb(0xFF, 0xE4, 0xEC))
                        setStroke(dp(1), if (dark) border else Color.rgb(0xF7, 0xC9, 0xD6))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(62), dp(62))
                }
                avatar.addView(ImageView(host).apply {
                    setImageResource(R.drawable.ic_piggy_overlay)
                    layoutParams = FrameLayout.LayoutParams(dp(50), dp(50), Gravity.CENTER)
                    contentDescription = "小猪存钱罐"
                })
                header.addView(avatar)
                val textColumn = LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { leftMargin = dp(12) }
                }
                textColumn.addView(TextView(host).apply {
                    text = title
                    textSize = 17f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(textColor)
                    maxLines = 2
                })
                if (note.isNotBlank()) {
                    textColumn.addView(TextView(host).apply {
                        text = note
                        textSize = 12f
                        setTextColor(noteColor)
                        setPadding(0, dp(4), 0, 0)
                        maxLines = 1
                    })
                }
                header.addView(textColumn)
                // v1.5.9：右上角改成真正的关闭按钮（旧版是纯装饰 ✦），
                // 错误 / 提示卡片嫌久可以一下关掉，不用等自动消失。
                header.addView(TextView(host).apply {
                    text = "✕"
                    textSize = 16f
                    gravity = Gravity.CENTER
                    setTextColor(noteColor)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(
                            if (dark) Color.rgb(0x4A, 0x3A, 0x48)
                            else Color.rgb(0xF6, 0xE6, 0xEC)
                        )
                    }
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    minimumWidth = dp(30)
                    minimumHeight = dp(30)
                    contentDescription = "关闭提示"
                    setOnClickListener { dismiss() }
                })
                card.addView(header)

                if (detail.isNotBlank()) {
                    card.addView(TextView(host).apply {
                        text = detail
                        textSize = 21f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(amountColor)
                        setPadding(dp(4), dp(14), dp(4), dp(2))
                        letterSpacing = 0.02f
                    })
                }
                // v1.4.2：允许只有次要按钮（「记错了」）没有主按钮的成功提示卡
                // v1.4.3：确认卡在「修改」之外再支持一个「记错了」次要按钮
                if (confirmLabel.isNotBlank() || editLabel?.isNotBlank() == true ||
                    misrecordLabel?.isNotBlank() == true
                ) {
                    val actions = LinearLayout(host).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(16), 0, 0)
                    }
                    fun pill(label: String, primary: Boolean, block: () -> Unit) =
                        TextView(host).apply {
                            text = label
                            textSize = 14f
                            typeface = Typeface.DEFAULT_BOLD
                            gravity = Gravity.CENTER
                            setPadding(dp(12), dp(10), dp(12), dp(10))
                            setTextColor(if (primary) Color.WHITE else accent)
                            background = GradientDrawable().apply {
                                cornerRadius = dp(999).toFloat()
                                if (primary) {
                                    // 主按钮也做一点渐变，比纯色更软
                                    orientation = GradientDrawable.Orientation.LEFT_RIGHT
                                    colors = intArrayOf(accent, (if (dark) PrimaryLight else PrimaryDark).toArgb())
                                } else {
                                    setColor(Color.TRANSPARENT)
                                    setStroke(dp(1), accent)
                                }
                            }
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                                .apply { rightMargin = dp(8) }
                            setOnClickListener {
                                dismiss()
                                runCatching(block)
                            }
                        }
                    if (confirmLabel.isNotBlank()) {
                        actions.addView(pill(confirmLabel, true, onConfirm))
                    }
                    editLabel?.takeIf { it.isNotBlank() }?.let { actions.addView(pill(it, false, onEdit)) }
                    misrecordLabel?.takeIf { it.isNotBlank() }?.let {
                        actions.addView(pill(it, false, onMisrecord))
                    }
                    actions.addView(pill(discardLabel, false, onDiscard))
                    card.addView(actions)
                }

                // v1.7.0：成功卡粒子放射层叠在卡片上（不拦截点击）；其余形态零额外开销
                // 修复：外层 FrameLayout 必须显式 WRAP_CONTENT，粒子层尺寸跟随卡片（见 SparkleBurstView.onMeasure），
                // 否则 MATCH_PARENT 的粒子层会把容器撑到整屏高，卡片被顶到屏幕顶部
                val motion = celebrate && AuroraEffects.isEnabled(host)
                val cardHost = if (motion) FrameLayout(host).apply {
                    addView(card, FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT
                    ))
                    addView(SparkleBurstView(host, intArrayOf(
                        accent,
                        (if (dark) PrimaryLight else Primary).toArgb(),
                        (if (dark) PrimaryDark else PrimaryLight).toArgb(),
                        0xFFFFD166.toInt()
                    )), FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT
                    ))
                } else card
                container.addView(cardHost, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ))

                val service = PaymentAccessibilityService.current()
                val type = when {
                    service != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 ->
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
                }
                val wm = host.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.BOTTOM
                    y = (12 * density).toInt()
                }
                wm.addView(container, params)
                // 轻柔入场：从底部浮上来 + 淡入，比硬弹出来更可爱
                container.alpha = 0f
                container.translationY = dp(26).toFloat()
                container.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(240L)
                    .start()
                // v1.7.0：成功卡卡片本体 0.90 → 1 回弹（Overshoot），并触发粒子放射
                if (motion) {
                    card.scaleX = 0.90f
                    card.scaleY = 0.90f
                    card.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(360L)
                        .setInterpolator(OvershootInterpolator(1.35f))
                        .start()
                    val burst = cardHost.getChildAt(1) as? SparkleBurstView
                    mainHandler.postDelayed({ runCatching { burst?.start() } }, 120L)
                }
                currentView = container
                result[0] = true
                val runnable = Runnable { dismiss() }
                dismissRunnable = runnable
                mainHandler.postDelayed(runnable, autoDismissMs)
            } catch (_: Exception) {
                result[0] = false
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await(1, TimeUnit.SECONDS) }
        return result[0]
    }

    /** 供外部在收到用户决定后立刻收起（避免自动消失前重复操作）。 */
    fun dismiss() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismissInternal()
        } else {
            mainHandler.post { dismissInternal() }
        }
    }

    private fun dismissInternal() {
        dismissRunnable?.let { runCatching { mainHandler.removeCallbacks(it) } }
        dismissRunnable = null
        currentView?.let { view ->
            runCatching {
                val host = PaymentAccessibilityService.current() ?: context
                (host.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view)
            }
            currentView = null
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private companion object {
        /**
         * v1.5.2：用户反馈卡片留存过长，整体收短。
         * v1.5.9：错误 / 纯提示再缩短一档，并新增右上角 ✕ 可随时手动关闭。
         */
        const val SUCCESS_VISIBLE_MS = 2_200L
        const val CORRECTION_VISIBLE_MS = 4_500L
        const val INFO_VISIBLE_MS = 2_000L
        const val CONFIRM_VISIBLE_MS = 6_000L
    }
}

/**
 * v1.7.0：成功卡粒子放射层。14 颗小圆点从卡片中心向外散开并淡出（620ms），
 * 只画在卡片范围内、不拦截触摸；卡片移除时自动取消动画。
 */
private class SparkleBurstView(
    context: Context,
    private val palette: IntArray
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var progress = 0f
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 620L
        interpolator = DecelerateInterpolator(1.3f)
        addUpdateListener {
            progress = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        isClickable = false
        isFocusable = false
    }

    /**
     * 尺寸跟随同层的第一张子视图（卡片）。不能用 MATCH_PARENT 让窗口决定尺寸——
     * 那会在 WRAP_CONTENT 的悬浮窗里量成整屏高，把底部卡片顶到顶部。
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val card = (parent as? FrameLayout)?.getChildAt(0)
        if (card != null && card.measuredWidth > 0 && card.measuredHeight > 0 && widthMeasureSpec != 0) {
            setMeasuredDimension(card.measuredWidth, card.measuredHeight)
        } else {
            setMeasuredDimension(0, 0)
        }
    }

    fun start() {
        progress = 0f
        animator.cancel()
        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (progress <= 0f || progress >= 1f) return
        val cx = width / 2f
        val cy = height / 2f
        val maxRadius = minOf(width, height) * 0.46f
        val density = resources.displayMetrics.density
        val fade = 1f - progress
        for (i in 0 until SPARK_COUNT) {
            val angle = (Math.PI * 2.0 * i / SPARK_COUNT) + 0.32
            val spread = 0.78f + 0.22f * ((i * 3) % 5) / 4f
            val dist = maxRadius * (0.22f + 0.78f * progress) * spread
            val px = cx + (Math.cos(angle) * dist).toFloat()
            val py = cy + (Math.sin(angle) * dist).toFloat()
            val radius = density * (2.2f + 2.6f * fade) * (0.8f + 0.4f * ((i * 7) % 3) / 2f)
            paint.color = palette[i % palette.size]
            paint.alpha = (235 * fade).toInt().coerceIn(0, 255)
            canvas.drawCircle(px, py, radius, paint)
        }
    }

    private companion object {
        const val SPARK_COUNT = 14
    }
}
