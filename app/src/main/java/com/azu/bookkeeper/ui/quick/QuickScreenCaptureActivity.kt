package com.azu.bookkeeper.ui.quick

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.azu.bookkeeper.BuildConfig
import com.azu.bookkeeper.automation.verify.OverlayVerifyView
import com.azu.bookkeeper.core.AutomationPause
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.domain.model.QuickCaptureRequest
import com.azu.bookkeeper.domain.model.QuickEntry
import com.azu.bookkeeper.domain.usecase.bill.AutoRecordUseCase
import com.azu.bookkeeper.domain.usecase.feedback.MisrecordRequest
import com.azu.bookkeeper.domain.usecase.feedback.ReportMisrecordUseCase
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.launch

/**
 * v1.4.3：常驻通知「识屏记账」按钮的落地页。
 *
 * 用户点通知栏的「识屏记账」→ 立刻读当前页面（无障碍节点优先、截图 OCR 兜底）→
 * 高置信度直接入账，其余情况打开预填表单。上层不新增权限、不复用摇一摇服务：
 * 透明 Activity 属于用户主动交互，可以合法触发识屏，完成后立即 finish。
 */
class QuickScreenCaptureActivity : ComponentActivity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var finished = false
    private val timeout = Runnable { finishOnce() }

    private val entry by lazy {
        EntryPointAccessors.fromApplication(applicationContext, QuickScreenCaptureEntryPoint::class.java)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        mainHandler.postDelayed(timeout, CAPTURE_TIMEOUT_MS)

        if (AutomationPause.isPaused(applicationContext)) {
            toast("识屏已暂停，可在通知栏点「恢复识屏」")
            finishOnce()
            return
        }
        val capture = runCatching { entry.lightweightCapture() }.getOrNull()
        if (capture == null) {
            toast("识屏组件不可用，已打开手动记账")
            openForm(null, "")
            finishOnce()
            return
        }
        // 节点读屏与截图通道都不可用时不硬闯，直接给手动入口
        if (capture.needsAuthorization() && !capture.captureChannelReady()) {
            toast("请先开启无障碍服务，已打开手动记账")
            openForm(null, "")
            finishOnce()
            return
        }
        capture.captureIntoForm(lifecycleScope) { outcome ->
            val amount = outcome.amountFen
            if (outcome.success && amount != null && amount > 0L) {
                handleRecognized(outcome, amount)
            } else {
                openForm(amount, outcome.remark)
                finishOnce()
            }
        }
    }

    /** 识别到金额后：高把握直接入账，否则打开预填表单；疑似重复也交给用户确认。 */
    private fun handleRecognized(outcome: CaptureOutcome, amount: Long) {
        lifecycleScope.launch {
            val recorder = runCatching { entry.autoRecord() }.getOrNull()
            if (recorder == null) {
                openForm(amount, outcome.remark)
                finishOnce()
                return@launch
            }
            val duplicate = runCatching {
                recorder.findRecentDuplicate(amount, outcome.merchant)
            }.getOrNull()
            if (duplicate != null) {
                openForm(amount, outcome.remark)
                finishOnce()
                return@launch
            }
            val usableMerchant = outcome.merchant.trim().let {
                it.length >= 2 && it !in setOf("支付", "付款", "账单", "已完成", "微信支付", "支付宝")
            }
            if (outcome.confidence < AUTO_RECORD_CONFIDENCE && !usableMerchant) {
                openForm(amount, outcome.remark)
                finishOnce()
                return@launch
            }
            val billId = runCatching {
                recorder(
                    amountFen = amount,
                    merchant = outcome.merchant,
                    goods = outcome.goods,
                    confidence = outcome.confidence,
                    rawText = outcome.rawText,
                    captureType = outcome.captureType,
                    billType = outcome.billType,
                    sourcePackage = outcome.packageName
                )
            }.getOrNull()?.getOrNull()
            if (billId != null) {
                runCatching {
                    entry.overlayVerify().showSuccess(
                        amount,
                        outcome.remark,
                        onMisrecord = { deleteRecordedMisrecord(outcome, billId) }
                    )
                }
                finishOnce()
            } else {
                openForm(amount, outcome.remark)
                finishOnce()
            }
        }
    }

    /** 成功卡点「记错了」：删除这笔并写负反馈（和主链路同一个闭环）。 */
    private fun deleteRecordedMisrecord(outcome: CaptureOutcome, billId: Long) {
        // 透明页此时已 finish，纠错回调可能晚于生命周期，使用独立作用域避免被取消
        correctionScope.launch {
            val result = runCatching {
                entry.reportMisrecord()(
                    MisrecordRequest(
                        billId = billId,
                        packageName = outcome.packageName,
                        rawText = outcome.rawText,
                        sourcePage = "notification_capture_success",
                        appVersion = BuildConfig.VERSION_NAME
                    )
                )
            }.getOrNull()
            val failed = (result as? Result.Error)?.error?.userMessage
                ?.ifBlank { "请稍后再试" }
            runCatching {
                entry.overlayVerify().showInfo(
                    title = if (result is Result.Success) "已删掉这笔，也记下了" else "删除没成功",
                    detail = failed ?: "这个页面会变得更谨慎，下次识别更准",
                    autoDismissMs = 4_000L
                )
            }
        }
    }

    private fun openForm(amountFen: Long?, remark: String) {
        runCatching {
            startActivity(
                QuickCaptureLauncher.intent(
                    this,
                    QuickCaptureRequest(
                        entry = QuickEntry.FG_NOTIFICATION,
                        amountFen = amountFen?.takeIf { it > 0L },
                        merchant = remark
                    )
                )
            )
        }.onFailure { toast("无法打开记账表单") }
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    private fun finishOnce() {
        if (finished) return
        finished = true
        runCatching { mainHandler.removeCallbacks(timeout) }
        finish()
        runCatching { overridePendingTransition(0, android.R.anim.fade_out) }
    }

    override fun onDestroy() {
        runCatching { mainHandler.removeCallbacks(timeout) }
        super.onDestroy()
    }

    private companion object {
        const val AUTO_RECORD_CONFIDENCE = 0.8f
        const val CAPTURE_TIMEOUT_MS = 30_000L
        /** 成功卡片的纠错回调晚于 Activity 生命周期，单独用进程级作用域执行。 */
        val correctionScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
        )
    }
}

/** 通知按钮只依赖识屏 / 自动记账 / 浮层 / 纠错四件事，惰性取避免注入失败闪退。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface QuickScreenCaptureEntryPoint {
    fun lightweightCapture(): LightweightCapture
    fun autoRecord(): AutoRecordUseCase
    fun overlayVerify(): OverlayVerifyView
    fun reportMisrecord(): ReportMisrecordUseCase
}
