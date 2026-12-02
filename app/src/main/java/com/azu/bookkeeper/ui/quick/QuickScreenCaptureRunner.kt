package com.azu.bookkeeper.ui.quick

import android.content.Context
import android.widget.Toast
import com.azu.bookkeeper.BuildConfig
import com.azu.bookkeeper.automation.service.PaymentAccessibilityService
import com.azu.bookkeeper.automation.verify.OverlayVerifyView
import com.azu.bookkeeper.core.AutomationPause
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.domain.model.QuickCaptureRequest
import com.azu.bookkeeper.domain.model.QuickEntry
import com.azu.bookkeeper.domain.usecase.bill.AutoRecordUseCase
import com.azu.bookkeeper.domain.usecase.feedback.MisrecordRequest
import com.azu.bookkeeper.domain.usecase.feedback.ReportMisrecordUseCase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * v1.4.5：通知栏「识屏记账」的真正执行器。
 *
 * 之前用透明 Activity 落地，点击后 Activity 立刻成为前台窗口，
 * 此时通知栏可能还没收起——识屏读到的就是通知栏本身，而不是用户想记的那个页面。
 * 现在改由常驻前台服务触发：
 * 1. 先等通知栏（com.android.systemui）不再处于活动窗口；
 * 2. 再给真实页面一点重绘时间；
 * 3. 之后才开始读屏 / 截图与记账。
 *
 * 关键点：全程没有新的 Activity 抢焦点，所以无障碍读到的 active window
 * 就是通知栏收起后回到前台的那个支付 / 账单页面。
 */
@Singleton
class QuickScreenCaptureRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val capture: LightweightCapture,
    private val autoRecord: AutoRecordUseCase,
    private val overlay: OverlayVerifyView,
    private val reportMisrecord: ReportMisrecordUseCase
) {

    /** 成功卡片的纠错回调可能晚于本次识屏，使用进程级作用域。 */
    private val correctionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 触发一次「通知栏识屏记账」。调用方只提供服务级作用域，不持有 Activity。 */
    fun start(scope: CoroutineScope) {
        scope.launch {
            if (AutomationPause.isPaused(context)) {
                toast("识屏已暂停，可在通知栏点「恢复识屏」")
                return@launch
            }
            if (!awaitNotificationShadeDismissed()) {
                // 通知栏还没收起就识屏只会把通知栏当成页面——宁可提示，也不误记
                toast("请先收起通知栏，再点「识屏记账」")
                return@launch
            }
            if (capture.needsAuthorization() && !capture.captureChannelReady()) {
                toast("请先开启无障碍服务，已打开手动记账")
                openForm(null, "")
                return@launch
            }
            capture.captureIntoForm(scope) { outcome ->
                val amount = outcome.amountFen
                if (outcome.success && amount != null && amount > 0L) {
                    handleRecognized(scope, outcome, amount)
                } else {
                    openForm(amount, outcome.remark)
                }
            }
        }
    }

    /**
     * 等通知栏收起并让真实页面回到前台。
     *
     * 无障碍可用时以 active window 的包名判断；部分 ROM 没有 SystemUI 包名可读时，
     * 退化为固定等待。超时仍停留在 SystemUI 则返回 false，绝不把通知栏当成记账页面。
     */
    private suspend fun awaitNotificationShadeDismissed(): Boolean {
        val service = PaymentAccessibilityService.current()
        if (service == null) {
            // 没有无障碍可判断，只能给通知栏收起留出时间（截图兜底路径）
            delay(NO_A11Y_SETTLE_MS)
            return true
        }
        val deadline = System.currentTimeMillis() + SHADE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val pkg = runCatching {
                service.rootInActiveWindow?.packageName?.toString()
            }.getOrNull()
            if (pkg.isNullOrBlank()) {
                // 读不到活动窗口时不硬等，给系统一点收起动画的时间
                delay(NO_A11Y_SETTLE_MS)
                return true
            }
            if (!pkg.contains("systemui", ignoreCase = true)) {
                // 通知栏已收起：再等一小会儿让目标页面完成重绘
                delay(REDRAW_SETTLE_MS)
                return true
            }
            delay(POLL_INTERVAL_MS)
        }
        return false
    }

    /** 识别到金额后：高把握直接入账，否则打开预填表单；疑似重复也交给用户确认。 */
    private fun handleRecognized(scope: CoroutineScope, outcome: CaptureOutcome, amount: Long) {
        scope.launch {
            val duplicate = runCatching {
                autoRecord.findRecentDuplicate(amount, outcome.merchant)
            }.getOrNull()
            if (duplicate != null) {
                openForm(amount, outcome.remark)
                return@launch
            }
            val usableMerchant = outcome.merchant.trim().let {
                it.length >= 2 && it !in setOf("支付", "付款", "账单", "已完成", "微信支付", "支付宝")
            }
            if (outcome.confidence < AUTO_RECORD_CONFIDENCE && !usableMerchant) {
                openForm(amount, outcome.remark)
                return@launch
            }
            val billId = runCatching {
                autoRecord(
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
                    overlay.showSuccess(
                        amount,
                        outcome.remark,
                        onMisrecord = { deleteRecordedMisrecord(outcome, billId) }
                    )
                }
            } else {
                openForm(amount, outcome.remark)
            }
        }
    }

    /** 成功卡点「记错了」：删除这笔并写负反馈（和主链路同一个闭环）。 */
    private fun deleteRecordedMisrecord(outcome: CaptureOutcome, billId: Long) {
        correctionScope.launch {
            val result = runCatching {
                reportMisrecord(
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
                overlay.showInfo(
                    title = if (result is Result.Success) "已删掉这笔，也记下了" else "删除没成功",
                    detail = failed ?: "这个页面会变得更谨慎，下次识别更准",
                    autoDismissMs = 4_000L
                )
            }
        }
    }

    private fun openForm(amountFen: Long?, remark: String) {
        runCatching {
            context.startActivity(
                QuickCaptureLauncher.intent(
                    context,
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
        runCatching { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
    }

    private companion object {
        const val AUTO_RECORD_CONFIDENCE = 0.8f
        /** 通知栏最长等待时间：超过就放弃本次识屏，避免把通知栏记成账单。 */
        const val SHADE_TIMEOUT_MS = 3_000L
        const val POLL_INTERVAL_MS = 100L
        /** 通知栏收起后给页面重绘的缓冲。 */
        const val REDRAW_SETTLE_MS = 250L
        /** 无无障碍 / 读不到活动窗口时的固定缓冲。 */
        const val NO_A11Y_SETTLE_MS = 500L
    }
}
