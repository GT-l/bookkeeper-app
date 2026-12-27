package com.azu.bookkeeper.ui.quick

import android.accessibilityservice.AccessibilityService
import com.azu.bookkeeper.automation.capture.ForegroundTarget
import android.content.Context
import android.widget.Toast
import com.azu.bookkeeper.BuildConfig
import com.azu.bookkeeper.automation.capture.ForegroundShadeGuard
import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer
import com.azu.bookkeeper.automation.capture.RefundPageGuard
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

/** 通知栏识屏由常驻服务执行，避免透明 Activity 抢走目标窗口焦点。 */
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
            val service = capture.awaitReader()
            if (service == null) {
                // v1.5.2：主动识屏时先说清楚是「功能关闭」，不是「这个页面识别不了」。
                // 通知栏这条路径必须有无障碍才能判断面板状态，没有就直接中止并提醒。
                com.azu.bookkeeper.automation.permission.A11yAlertBus.publish(
                    com.azu.bookkeeper.automation.permission.AccessibilityAnomaly(
                        title = "识屏服务未连接",
                        detail = "系统里的「少花点儿」无障碍服务没有连接，主动识屏无法读取页面。",
                        advice = "点「去开启」回到系统无障碍页面打开少花点儿，再点通知栏的识屏按钮。",
                        signature = "notification_capture_closed:${System.currentTimeMillis() / 60_000L}"
                    )
                )
                toast("识屏服务未连接，请稍后重试或检查无障碍设置")
                return@launch
            }
            toast("正在识别屏幕上这一笔…")
            val ready = scope.awaitCapture(SHADE_TIMEOUT_MS + 500L) {
                kotlinx.coroutines.withContext(Dispatchers.IO) { awaitTargetPageReady(service) }
            }
            if (ready != true) {
                com.azu.bookkeeper.core.CaptureLog.w(
                    context, "CAPTURE",
                    "未能确认前台窗口（12s 超时，未进入读屏/截图兜底），state=${service.foregroundState()}"
                )
                com.azu.bookkeeper.core.CaptureDiagnostics.record(
                    context,
                    com.azu.bookkeeper.core.CaptureReport(
                        timeMillis = System.currentTimeMillis(),
                        reason = com.azu.bookkeeper.core.CaptureFailReason.NO_CHANNEL,
                        steps = listOf(
                            com.azu.bookkeeper.core.DiagnosticStep(
                                "前台窗口确认", false, "系统持续未下发前台应用窗口，可彻底关闭当前 App 重进后重试"
                            )
                        )
                    )
                )
                toast("未能读取前台窗口，可彻底关闭当前 App 重进后重试")
                return@launch
            }
            if (capture.needsAuthorization() && !capture.captureChannelReady()) {
                toast("请先开启无障碍服务，已打开手动记账")
                openForm(null, "")
                return@launch
            }
            // v1.4.6：这条路径只读目标应用活动窗口里的可见节点，避免把离屏内容记进来
            capture.captureIntoForm(scope, visibleOnly = true) { outcome: CaptureOutcome ->
                val amount = outcome.amountFen
                if (outcome.success && amount != null && amount > 0L) {
                    handleRecognized(scope, outcome, amount)
                } else if (outcome.needAnnotation && outcome.rawText.isNotBlank()) {
                    // v1.5.1：有文字没金额 → 逐行标注界面（通知栏入口）
                    // 显式 <Unit>：Kotlin 对 Unit-returning lambda 的 runCatching<T> 推断有问题（CI L91 报错）
                    runCatching<Unit> {
                        context.startActivity(
                            TextAnnotationActivity.intent(
                                context, outcome.rawText, outcome.packageName
                            )
                        )
                        Unit
                    }.onFailure { openForm(null, "") }
                } else {
                    openForm(amount, outcome.remark)
                }
            }
        }
    }

    /** 只对确认展开的系统面板调用专用收起动作。窗口未知时等待，避免退出用户当前页面。 */
    private suspend fun awaitTargetPageReady(
        service: PaymentAccessibilityService
    ): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + SHADE_TIMEOUT_MS
        var collapseAttempts = 0
        var prompted = false
        var unknownSince = 0L
        var loggedUnknownFallback = false
        // 先给系统一个「点击动作后自动收起」的机会
        delay(INITIAL_SETTLE_MS)
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val state = service.foregroundState()
            when (state) {
                ForegroundTarget.State.APP -> {
                    // 通知栏已收起：再等一小会儿让目标页面完成重绘
                    delay(REDRAW_SETTLE_MS)
                    return true
                }
                ForegroundTarget.State.PANEL -> {
                    unknownSince = 0L
                    if (android.os.Build.VERSION.SDK_INT >= 31 && collapseAttempts < MAX_COLLAPSE_ATTEMPTS) {
                        collapseAttempts++
                        runCatching {
                            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                        }
                        delay(COLLAPSE_SETTLE_MS)
                        continue
                    }
                    val behind = PaymentAccessibilityService.peekVisibleTargetPage()
                    if (behind != null &&
                        (ForegroundShadeGuard.hasPaymentEvidence(behind.text) ||
                            PaymentScreenRecognizer.hasTransactionSignal(behind.text))
                    ) {
                        // 面板后面的页面就是用户要记的那一笔：直接识别，不再要求上滑
                        delay(REDRAW_SETTLE_MS)
                        return true
                    }
                    if (!prompted) {
                        toast(SHADE_PROMPT)
                        prompted = true
                    }
                    delay(POLL_INTERVAL_MS)
                }
                else -> {
                    // 暂时读不到窗口：先给动画恢复留一段宽限；
                    // 若系统窗口表持续 UNKNOWN（真机实测 ColorOS 卡丢微信窗口、ActiveWindowId=-1），
                    // 不死等到 12s 静默退出，放行进入读屏/截图兜底，让 OCR 通道尝试识别。
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (unknownSince == 0L) unknownSince = now
                    val unknownMs = now - unknownSince
                    if (ForegroundTarget.shouldFallbackOnUnknown(
                            state, unknownMs, UNKNOWN_FALLBACK_MS
                        )) {
                        if (!loggedUnknownFallback) {
                            loggedUnknownFallback = true
                            com.azu.bookkeeper.core.CaptureLog.w(
                                context, "CAPTURE",
                                "前台窗口持续 UNKNOWN ${unknownMs}ms，降级放行读屏/截图兜底"
                            )
                        }
                        delay(REDRAW_SETTLE_MS)
                        return true
                    }
                    delay(POLL_INTERVAL_MS)
                }
            }
        }
        return false
    }

    /** 识别到金额后：高把握直接入账，否则打开预填表单；疑似重复也交给用户确认。 */
    private fun handleRecognized(scope: CoroutineScope, outcome: CaptureOutcome, amount: Long) {
        scope.launch {
            // v1.4.7：通知栏一键识屏是独立写库链路（不经过 CaptureCoordinator），
            // 必须在最终 write 前显式过退款门禁；本入口固定 visibleOnly=true，只读可见节点，
            // 退款否定词可能画在自绘 / 离屏节点上，所以额外补一次完整快照只用于否定判定
            // （不用于金额/商户抽取，识别口径与 v1.4.6 完全一致）。
            val guardText = buildString {
                append(outcome.rawText)
                val full = scope.awaitCapture(2_000L) {
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        PaymentAccessibilityService.readScreenSnapshot(visibleOnly = false)?.text.orEmpty()
                    }
                } ?: run {
                    toast("账单复核超时，请核对后再保存")
                    openForm(amount, outcome.remark)
                    return@launch
                }
                if (full.isNotBlank()) {
                    append('\n').append(full)
                }
            }
            if (RefundPageGuard.shouldSkipAutoRecord(guardText)) {
                toast("识别到退款页面，请用「资金往来 → 退款管理」登记")
                openForm(amount, outcome.remark)
                return@launch
            }
            val duplicate = if (outcome.hasReceiptReference) null else runCatching {
                autoRecord.findRecentDuplicate(amount, outcome.merchant)
            }.getOrNull()
            if (duplicate != null) {
                toast("已找到同额账单，请核对后再保存")
                openForm(amount, outcome.remark)
                return@launch
            }
            val usableMerchant = outcome.merchant.trim().let {
                it.length >= 2 && it !in setOf("支付", "付款", "账单", "已完成", "微信支付", "支付宝")
            }
            if (!outcome.hasReceiptEvidence || (outcome.confidence < AUTO_RECORD_CONFIDENCE && !usableMerchant)) {
                toast("已识别 " + com.azu.bookkeeper.core.Money.format(amount) + "，请核对后保存")
                openForm(amount, outcome.remark)
                return@launch
            }
            val result = runCatching {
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
            }.getOrNull()
            if (result is com.azu.bookkeeper.core.Result.Error &&
                result.error.code == com.azu.bookkeeper.automation.dedup.ReceiptMatch.DUPLICATE) {
                toast("该订单已记账")
                return@launch
            }
            val billId = result?.getOrNull()
            if (billId != null) {
                val shown = runCatching {
                    overlay.showSuccess(
                        amount,
                        outcome.remark,
                        onMisrecord = { deleteRecordedMisrecord(outcome, billId) },
                        // v1.5.2：成功卡新增「改一下」——先标注识别文字，再进编辑表单
                        onEdit = { openAnnotationThenEdit(outcome.rawText, outcome.packageName, billId) }
                    )
                }.getOrDefault(false)
                if (!shown) toast("已记账 " + com.azu.bookkeeper.core.Money.format(amount))
                capture.recordSuccessful(outcome)
            } else {
                toast("未能自动保存，请核对账单")
                openForm(amount, outcome.remark)
            }
        }
    }

    /** 成功卡「改一下」：复用逐行标注流程，标注保存后继续编辑这笔（无原文直跳编辑）。 */
    private fun openAnnotationThenEdit(rawText: String, packageName: String, billId: Long) {
        val intent = if (rawText.isNotBlank()) {
            TextAnnotationActivity.intentForEdit(context, rawText, packageName, billId)
        } else {
            com.azu.bookkeeper.ui.navigation.AppEntryRouter.intentToBillEdit(context, billId)
        }
        // 显式 <Unit>：Kotlin 对 Unit-returning lambda 的 runCatching<T> 推断有问题
        runCatching<Unit> {
            context.startActivity(intent)
            Unit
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
                    autoDismissMs = 2_800L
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
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
        }
    }

    private companion object {
        const val AUTO_RECORD_CONFIDENCE = 0.8f
        /** 通知栏最长等待时间（v1.4.6：3s → 12s，让用户从容上滑，不用拼手速）。 */
        const val SHADE_TIMEOUT_MS = 12_000L
        /** UNKNOWN 宽限 3 秒后放行截图兜底；超时后仍失败才走上方失败提示。 */
        private const val UNKNOWN_FALLBACK_MS = 3_000L
        const val POLL_INTERVAL_MS = 200L
        /** 通知栏收起后给页面重绘的缓冲。 */
        const val REDRAW_SETTLE_MS = 250L
        /** 仅在确认面板展开时尝试专用收起动作，最多两次。 */
        const val MAX_COLLAPSE_ATTEMPTS = 2
        /** 点动作后先给系统自动收起面板的时间。 */
        const val INITIAL_SETTLE_MS = 180L
        /** 等待系统完成收起动画。 */
        const val COLLAPSE_SETTLE_MS = 320L
        const val SHADE_PROMPT = "请上滑收起通知栏，收起后会自动识别"
    }
}
