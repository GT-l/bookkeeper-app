package com.azu.bookkeeper.ui.quick

import android.content.Context
import android.widget.Toast
import com.azu.bookkeeper.BuildConfig
import com.azu.bookkeeper.automation.capture.ForegroundShadeGuard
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

/**
 * v1.4.5：通知栏「识屏记账」的真正执行器。
 *
 * 之前用透明 Activity 落地，点击后 Activity 立刻成为前台窗口，
 * 此时通知栏可能还没收起——识屏读到的就是通知栏本身，而不是用户想记的那个页面。
 * 现在改由常驻前台服务触发：
 * 1. 先等通知栏（com.android.systemui）不再处于活动窗口，最长 12 秒；
 * 2. 面板还在时提示「请上滑收起通知栏，收起后会自动识别」，收起后自动继续；
 * 3. 再给真实页面一点重绘时间，然后才开始读屏 / 截图与记账。
 *
 * v1.4.6：不尝试自动收起系统面板；读不到活动窗口或无障碍未连接时不再放行，
 * 而是继续等 / 明确失败，绝不把通知栏当成记账页面。
 * 这条路径只读目标应用活动窗口里的可见节点（visibleOnly）。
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
            val service = PaymentAccessibilityService.current()
            if (service == null) {
                // 没有无障碍就无法判断通知栏是否收起；按用户决定不硬读，直接提示
                toast("无障碍服务未连接，无法确认通知栏已收起；请先在设置 → 无障碍里打开少花点儿")
                return@launch
            }
            if (!awaitNotificationShadeDismissed(service)) {
                toast("通知栏还没收起，已取消本次识屏；请上滑收起后再点")
                return@launch
            }
            if (capture.needsAuthorization() && !capture.captureChannelReady()) {
                toast("请先开启无障碍服务，已打开手动记账")
                openForm(null, "")
                return@launch
            }
            // v1.4.6：这条路径只读目标应用活动窗口里的可见节点，避免把离屏内容记进来
            capture.captureIntoForm(scope, visibleOnly = true) { outcome ->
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
     * 按用户决定不尝试自动收起系统面板：面板还在时提示一次「上滑收起后自动识别」，
     * 然后继续等（最长 [SHADE_TIMEOUT_MS]）；收起后自动继续，无需再次点击。
     *
     * 读不到活动窗口 / 读不到窗口列表时**不再放行**：那段时间继续等面板收起，
     * 超时直接失败，绝不把通知栏当成记账页面。
     */
    private suspend fun awaitNotificationShadeDismissed(
        service: PaymentAccessibilityService
    ): Boolean {
        val deadline = System.currentTimeMillis() + SHADE_TIMEOUT_MS
        var prompted = false
        while (System.currentTimeMillis() < deadline) {
            when (shadeState(service)) {
                false -> {
                    // 通知栏已收起：再等一小会儿让目标页面完成重绘
                    delay(REDRAW_SETTLE_MS)
                    return true
                }
                else -> {
                    if (!prompted) {
                        toast(SHADE_PROMPT)
                        prompted = true
                    }
                    delay(POLL_INTERVAL_MS)
                }
            }
        }
        return false
    }

    /**
     * true = 面板仍在；false = 已收起；null = 暂时读不到，继续等。
     *
     * 活动窗口包名不是 SystemUI 时也不立刻放行：部分 ROM 面板展开时仍把下层应用
     * 报成活动窗口，所以还要扫一遍窗口列表，确认没有处于 active / focused 的 SystemUI 窗口。
     */
    private fun shadeState(service: PaymentAccessibilityService): Boolean? {
        val activePkg = runCatching {
            service.rootInActiveWindow?.packageName?.toString()
        }.getOrNull()
        if (!activePkg.isNullOrBlank() && ForegroundShadeGuard.isSystemUiPackage(activePkg)) {
            return true
        }
        val windows = runCatching { service.getWindows() }.getOrNull() ?: return null
        var appWindowActive = false
        for (w in windows) {
            val pkg = runCatching { w.root?.packageName?.toString().orEmpty() }.getOrDefault("")
            if (pkg.isBlank()) continue
            val active = runCatching { w.isActive || w.isFocused }.getOrDefault(false)
            if (ForegroundShadeGuard.isSystemUiPackage(pkg)) {
                if (active) return true
            } else if (active) {
                appWindowActive = true
            }
        }
        if (appWindowActive) return false
        if (!activePkg.isNullOrBlank()) return false
        return null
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
                val full = runCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        PaymentAccessibilityService.readScreenSnapshot(visibleOnly = false)
                    }
                }.getOrNull()?.text.orEmpty()
                if (full.isNotBlank()) {
                    append('\n').append(full)
                }
            }
            if (RefundPageGuard.shouldSkipAutoRecord(guardText)) {
                toast("识别到退款页面，请用「资金往来 → 退款管理」登记")
                openForm(amount, outcome.remark)
                return@launch
            }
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
        /** 通知栏最长等待时间（v1.4.6：3s → 12s，让用户从容上滑，不用拼手速）。 */
        const val SHADE_TIMEOUT_MS = 12_000L
        const val POLL_INTERVAL_MS = 200L
        /** 通知栏收起后给页面重绘的缓冲。 */
        const val REDRAW_SETTLE_MS = 250L
        const val SHADE_PROMPT = "请上滑收起通知栏，收起后会自动识别"
    }
}
