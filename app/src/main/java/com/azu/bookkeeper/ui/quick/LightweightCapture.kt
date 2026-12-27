package com.azu.bookkeeper.ui.quick

import android.content.Context
import android.widget.Toast
import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer
import com.azu.bookkeeper.automation.capture.RefundPageGuard
import com.azu.bookkeeper.automation.feedback.PageFingerprint
import com.azu.bookkeeper.automation.capture.ScreenTextCollector
import com.azu.bookkeeper.automation.learning.AdjacentPagePolicy
import com.azu.bookkeeper.automation.learning.AdjacentPageTracker
import com.azu.bookkeeper.automation.learning.AnnotationPositionTracker
import com.azu.bookkeeper.automation.learning.ManualPageLearningUseCase
import com.azu.bookkeeper.automation.learning.PageTextAnnotationUseCase
import com.azu.bookkeeper.automation.learning.TextAnnotationPolicy
import com.azu.bookkeeper.automation.permission.A11yAlertBus
import com.azu.bookkeeper.automation.permission.AccessibilityAnomaly
import com.azu.bookkeeper.automation.permission.PermissionGuide
import com.azu.bookkeeper.automation.service.CaptureHealthNotifier
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.automation.ocr.FieldExtractor
import com.azu.bookkeeper.automation.ocr.OcrIpcClient
import com.azu.bookkeeper.automation.ocr.PaymentTextAnalyzer
import com.azu.bookkeeper.automation.ocr.UiChromeText
import com.azu.bookkeeper.automation.service.PaymentAccessibilityService
import com.azu.bookkeeper.core.CaptureDiagnostics
import com.azu.bookkeeper.core.composeRemark
import com.azu.bookkeeper.data.local.datastore.AutomationSettingsDataStore
import com.azu.bookkeeper.core.CaptureFailReason
import com.azu.bookkeeper.core.CaptureReport
import com.azu.bookkeeper.core.DiagnosticStep
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.core.di.MainDispatcher
import com.azu.bookkeeper.domain.model.QuickCaptureRequest
import com.azu.bookkeeper.domain.model.CaptureType
import com.azu.bookkeeper.domain.model.QuickEntry
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 识屏结果。
 *
 * [confidence] 是「抽取置信度」（金额 0.5 / 商户 +0.3 / 支付成功 +0.2），不是 OCR 引擎置信度。
 * 上层用它决定后续动作：高 → 直接记账，中 → 弹小弹窗确认，低 → 打开完整表单。
 * [goods] 是购买内容（商品名）；识别不出来就是空串，不提示、不确认，直接当成没有。
 */
data class CaptureOutcome(
    val amountFen: Long?,
    val merchant: String,
    val reason: CaptureFailReason? = null,
    val detail: String = "",
    val confidence: Float = 0f,
    val captureType: CaptureType = CaptureType.NONE,
    val rawText: String = "",
    /** v1.4.3：节点读屏时的来源包名，供「记错了」对齐页面指纹；截屏兜底时可能为空。 */
    val packageName: String = "",
    val goods: String = "",
    /**
     * v1.3.19：收入还是支出。
     *
     * 以前摇一摇链路一路默认 EXPENSE（AutoRecordUseCase 里写死），
     * 于是「微信收款」被记成支出、总额被撑大。现在按页面文本判定后再往下传。
     */
    val billType: com.azu.bookkeeper.domain.model.BillType =
        com.azu.bookkeeper.domain.model.BillType.EXPENSE,
    /** 受 [规则二] 约束：商品名疑似 OCR 误识别，上层据此弹固定提醒（不阻断记账）。 */
    val goodsWarning: Boolean = false,
    /**
     * v1.5.1：识别到了文字但没有抽到金额。上层据此拉起逐行标注界面，
     * 让用户标哪行是金额/用途/备注、是支付还是收款，作为下次识别依据。
     */
    val parentHash: String = "",
    val needAnnotation: Boolean = false
) {
    val success: Boolean get() = reason == null

    /** 只有确认单笔交易，快捷入口才允许跳过人工确认。 */
    val hasReceiptEvidence: Boolean get() =
        com.azu.bookkeeper.automation.capture.BillPagePolicy.canSubmit(
            com.azu.bookkeeper.automation.capture.WechatReceipt.classify(packageName, "", rawText), rawText, packageName
        )

    // 有单号的单笔凭据直接交给事务核对，不让 24 小时同商户同价提示抢先打开新建表单。
    val hasReceiptReference: Boolean get() = hasReceiptEvidence &&
        com.azu.bookkeeper.automation.dedup.ReceiptMatch.ids(rawText).isNotEmpty()

    val remark: String get() = composeRemark(merchant, goods)
}

/**
 * 快捷入口识屏器。
 *
 * **主链路已改为「无障碍节点读屏」**（这也是钱迹等主流记账 App 在 Android 上的做法）：
 * 摇一摇/悬浮球命中 → 直接读当前页面节点树里的 text/contentDescription →
 * 用 [PaymentTextAnalyzer] 提取金额与商户 → 打开带预填的表单让用户确认。
 *
 * 为什么换掉「截屏 + OCR」当主路径：
 * - 截屏要录屏授权、Android 14 还不能复用会话；
 * - 支付宝/微信账单页普遍 FLAG_SECURE，截出来是全黑；
 * - 部分 ROM 的 takeScreenshot 会 native 崩溃，Java 层接不住。
 * 而读节点是纯 Binder 数据，不需要授权、不怕 FLAG_SECURE、不会崩。
 *
 * 截屏 OCR 降级为**兜底**：只有在节点读不到金额、且截图通道确实可用时才尝试。
 * 任何一步失败都会：
 * 1) 记录完整步骤到 [CaptureDiagnostics]（自检页可查）；
 * 2) 进度通知改成「识屏失败：<具体原因>」；
 * 3) Toast 一句话原因；
 * 4) 自动打开记账表单让用户手动输入。
 */
@Singleton
class LightweightCapture @Inject constructor(
    @ApplicationContext private val context: Context,
    private val channels: com.azu.bookkeeper.automation.capture.CaptureChannels,
    private val ocrIpc: OcrIpcClient,
    private val analyzer: PaymentTextAnalyzer,
    private val extractor: FieldExtractor,
    private val automationSettings: AutomationSettingsDataStore,
    private val manualPageLearning: ManualPageLearningUseCase,
    private val annotationUseCase: PageTextAnnotationUseCase,
    private val permissionGuide: PermissionGuide,
    private val progress: CaptureProgressNotifier,
    @MainDispatcher private val mainDispatcher: CoroutineDispatcher,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    /**
     * 是否需要先引导授权。
     *
     * 现在主链路是节点读屏：只要无障碍服务连着就能识屏，**不需要任何截屏授权**。
     * 只有「无障碍服务没连 + 截图通道也不可用」时才需要引导。
     */
    fun needsAuthorization(): Boolean =
        !channels.accessibilityServiceConnected() && channels.needsAuthorization()

    /**
     * v1.3.12：截图兜底通道是否真的可用（无障碍截屏或媒体投影会话任一）。
     *
     * 摇一摇失败后用它判断要不要拉起一次录屏授权：
     * 微信账单详情这类自绘页面节点为空，必须靠截图 OCR；而媒体投影会话
     * 在 App 重启后必然失效，不主动引导就永远是「两条通道都不可用」。
     */
    fun captureChannelReady(): Boolean = channels.anyChannelReady()

    /** 系统重绑是异步的，给主动识屏短暂等待时间，不修改系统开关。 */
    suspend fun awaitReader(): PaymentAccessibilityService? {
        PaymentAccessibilityService.current()?.let { return it }
        if (!permissionGuide.isAccessibilityEnabled()) return null
        repeat(8) {
            kotlinx.coroutines.delay(150)
            PaymentAccessibilityService.current()?.let { return it }
        }
        return null
    }

    /** 媒体投影是否已有会话（用于区分「没授权」和「授权了但截失败」）。 */
    fun projectionSessionActive(): Boolean = channels.projectionReady()

    /**
     * @param visibleOnly v1.4.6：通知栏识屏传 true，只读目标应用活动窗口的可见节点；
     *                    摇一摇等其它入口保持默认 false，采集口径不变。
     */
    fun captureIntoForm(
        scope: CoroutineScope,
        visibleOnly: Boolean = false,
        onResult: (CaptureOutcome) -> Unit
    ) {
        scope.launch(mainDispatcher) {
            val result = try {
                scope.awaitCapture(16_000L) {
                    var outcome: CaptureOutcome? = null
                    readOnce(visibleOnly) { outcome = it }
                    checkNotNull(outcome)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                progress.clear()
                throw cancelled
            } catch (error: Throwable) {
                Timber.w(error, "主动识屏未能启动")
                CaptureOutcome(null, "", CaptureFailReason.UNKNOWN)
            }
            val finalResult = result ?: CaptureOutcome(null, "", CaptureFailReason.RECOGNITION_TIMEOUT)
            if (finalResult.reason == CaptureFailReason.RECOGNITION_TIMEOUT ||
                finalResult.reason == CaptureFailReason.UNKNOWN) {
                progress.clear()
                runCatching { progress.showFailed(manualEntryIntent(), finalResult.reason) }
                runCatching { toast(finalResult.reason.title) }
            }
            onResult(finalResult)
        }
    }

    private suspend fun readOnce(visibleOnly: Boolean, onResult: (CaptureOutcome) -> Unit) {
        withContext(mainDispatcher) read@{
            // v1.5.2：用户主动识屏时先看无障碍系统开关。关着就直接提醒「功能已关闭」，
            // 不再走到「截图也没成功 / 该页面无法自动记账」这种让人误判的提示。
            // 这一步放在所有入口（摇一摇 / 通知栏 / 悬浮球）共用的管线起点，避免各入口漏检。
            val reader = awaitReader()
            val a11yEnabled = permissionGuide.isAccessibilityEnabled()
            val a11yDead = a11yEnabled && reader == null && !channels.projectionReady()
            if (!a11yEnabled || a11yDead) {
                val anomaly = AccessibilityAnomaly(
                    title = if (a11yDead) "无障碍已授权，服务暂未连接" else "识屏功能已关闭",
                    detail = if (a11yDead) {
                        "系统设置里无障碍开关是开的，但识屏服务其实没有在运行" +
                            "，读不到页面内容。"
                    } else {
                        "系统里的「少花点儿」无障碍服务处于关闭状态，识屏读不到页面内容。" +
                            "这不是页面识别不了，是功能开关没开。"
                    },
                    advice = if (a11yDead) {
                        "点「去开启」进系统无障碍页，把「少花点儿」关掉再重新打开一次。"
                    } else {
                        "点「去开启」回到系统无障碍页面，把「少花点儿」打开后再识屏。"
                    },
                    // 一分钟内同一个现场只提醒一次，避免连续摇动连弹。
                    signature = "manual_capture_${if (a11yDead) "dead" else "closed"}:${System.currentTimeMillis() / 60_000L}"
                )
                A11yAlertBus.publish(anomaly)
                runCatching {
                    CaptureHealthNotifier.notifyUnavailable(
                        context,
                        if (a11yDead) "无障碍已授权，服务暂未连接，请把少花点儿关掉再打开"
                        else "识屏功能已关闭，请到系统无障碍里打开少花点儿"
                    )
                }
                toast(
                    if (a11yDead) "服务暂未连接，请稍后重试，持续未恢复再检查无障碍设置"
                    else "识屏功能已关闭，请先到设置 → 无障碍打开少花点儿"
                )
                onResult(
                    CaptureOutcome(
                        amountFen = null,
                        merchant = "",
                        reason = CaptureFailReason.ACCESSIBILITY_NOT_CONNECTED,
                        detail = if (a11yDead) "主动识屏时无障碍开关开着但服务未运行" else "主动识屏时无障碍系统开关已关闭"
                    )
                )
                return@read
            }
            // v1.3.22 问题二方案 D：读取可选解析调试开关（默认关）
            val parseTraceEnabled = runCatching {
                automationSettings.parseTraceEnabled.first()
            }.getOrDefault(false)
            val steps = mutableListOf<DiagnosticStep>()
            val startedAt = System.currentTimeMillis()
            // 节点读屏拿到的来源包名，供「记错了」的页面指纹使用（v1.4.3）
            var pagePackage = ""

            fun record(reason: CaptureFailReason?, rawText: String) {
                runCatching {
                    CaptureDiagnostics.record(
                        context,
                        CaptureReport(startedAt, reason, steps.toList(), rawText)
                    )
                }
            }

            fun fail(
                reason: CaptureFailReason,
                detail: String,
                rawText: String = "",
                needAnnotation: Boolean = false,
                userMessage: String? = null
            ) {
                com.azu.bookkeeper.core.CaptureLog.w(context, "CAPTURE", "失败 ${reason.name}：$detail")
                steps += DiagnosticStep(reason.title, false, detail)
                Timber.w("识屏失败: %s | %s", reason.name, detail)
                record(reason, rawText)
                runCatching { progress.showFailed(manualEntryIntent(), reason) }
                // v1.5.1：完全没识别出文字时给明确文案「该页面无法自动记账」；
                // 有文字但抽不到金额时不在这里弹 toast，交给上层拉标注界面。
                // v1.6.2：参数 userMessage 用于说明「截图兜底为什么没跑起来」。
                val message = when {
                    needAnnotation -> "这个页面识别到文字，但没认出金额，来标一下下次就认识了"
                    userMessage != null -> userMessage
                    else -> "识屏失败：${reason.title}"
                }
                if (reason != CaptureFailReason.UNKNOWN) runCatching { toast(message) }
                onResult(CaptureOutcome(null, "", reason, detail,
                    rawText = if (needAnnotation) rawText else "", packageName = pagePackage, needAnnotation = needAnnotation))
            }

            // v1.5.1：该页面上次用户标注的方向；succeed 判 billType 时优先采用。
            // 必须在 try 之前声明——succeed 是局部函数，无法引用其后声明的变量。
            var annotationDirection = ""

            suspend fun succeed(
                amountFen: Long,
                merchant: String,
                goods: String,
                confidence: Float,
                rawText: String,
                captureType: CaptureType,
                goodsWarning: Boolean = false
            ) {
                // v1.5.2：金额 <= 0（OCR 把「-8.00」/「0.00」当金额）绝不自动记账。
                // 调用方只在金额 > 0 时才走到这里，这里是最后一道防御。
                if (amountFen <= 0L) {
                    fail(CaptureFailReason.EXTRACT_EMPTY, "金额无效", rawText, needAnnotation = true)
                    return
                }
                // v1.3.29 真机日志：10:28 三次摇一摇都在「全部账单」列表页，
                // 一屏同时有 -10.00 / -16.00 / -416.00，却各记了一笔（billId 88/89/90）。
                // 列表页取哪一笔都是猜，直接拦掉，提示用户点开单笔账单详情。
                if (UiChromeText.isBillListPage(rawText)) {
                    com.azu.bookkeeper.core.CaptureLog.w(
                        context, "CAPTURE",
                        "账单列表页拦截，不自动记账 preview=${ScreenTextCollector.preview(rawText)}"
                    )
                    fail(CaptureFailReason.NOT_SINGLE_BILL, "识别到列表页多笔金额", rawText)
                    return
                }
                if (com.azu.bookkeeper.automation.capture.BillPagePolicy.rejectScreen(pagePackage, rawText)
                ) {
                    fail(CaptureFailReason.NOT_SINGLE_BILL, "请打开已完成的单笔账单详情再试", rawText)
                    return
                }
                val remark = composeRemark(merchant, goods)
                // v1.4.2+：退款到账页含「已到账」，会被判收入；退款是冲正不是新交易，
                // 摇一摇入口单独挡住（该链路不经过 CaptureCoordinator）。
                if (RefundPageGuard.shouldSkipAutoRecord(rawText)) {
                    fail(CaptureFailReason.NOT_SINGLE_BILL, "识别到退款页面，请用退款管理登记", rawText)
                    return
                }
                // v1.5.4：主动识屏读到抖音视频流（别人的订单截图）也不当自己的账。
                if (com.azu.bookkeeper.automation.capture.DouyinVideoFeedGuard.shouldSkip(pagePackage, rawText)) {
                    fail(CaptureFailReason.NOT_SINGLE_BILL, "这是抖音视频里的订单，不是你的账单", rawText)
                    return
                }
                // v1.3.19：按页面文本判收入/支出（收款、到账类页面不再被记成支出）
                // v1.5.1：用户上次在该页面标注的方向优先，作为「下次识别依据」
                val receiptDirection = if (pagePackage == PaymentScreenRecognizer.WECHAT)
                    com.azu.bookkeeper.automation.capture.WechatReceipt.direction(rawText) else null
                val billType = when {
                    receiptDirection == com.azu.bookkeeper.automation.capture.BillDirection.INCOME ->
                        com.azu.bookkeeper.domain.model.BillType.INCOME
                    receiptDirection == com.azu.bookkeeper.automation.capture.BillDirection.EXPENSE ->
                        com.azu.bookkeeper.domain.model.BillType.EXPENSE
                    annotationDirection == TextAnnotationPolicy.DIRECTION_INCOME ->
                        com.azu.bookkeeper.domain.model.BillType.INCOME
                    annotationDirection == TextAnnotationPolicy.DIRECTION_EXPENSE ->
                        com.azu.bookkeeper.domain.model.BillType.EXPENSE
                    // v1.5.8：支付宝收款页「转账成功 + 已存入余额」被冻结词表转出优先误判支出，
                    // 用户标注方向最优先，其后用结构判据覆盖，最后才退回旧 looksLikeIncome。
                    com.azu.bookkeeper.automation.capture.TransferIncomeGuard.direction(rawText) ==
                        com.azu.bookkeeper.automation.capture.BillDirection.INCOME ->
                        com.azu.bookkeeper.domain.model.BillType.INCOME
                    // v1.5.9：普通消费页有「支付成功 / 消费成功」等支出强信号时直接判支出，
                    // 防止带「入账金额 / 到账金额」等字段名的支出被 looksLikeIncome 判成收入。
                    com.azu.bookkeeper.automation.capture.TransferIncomeGuard.direction(rawText) ==
                        com.azu.bookkeeper.automation.capture.BillDirection.EXPENSE ->
                        com.azu.bookkeeper.domain.model.BillType.EXPENSE
                    PaymentScreenRecognizer.looksLikeIncome(rawText) ->
                        com.azu.bookkeeper.domain.model.BillType.INCOME
                    else -> com.azu.bookkeeper.domain.model.BillType.EXPENSE
                }
                // 只保存当时的页面上下文，入账成功回调才允许增加学习次数。
                val parentHash = if (captureType == CaptureType.ACCESSIBILITY_TEXT)
                    AdjacentPageTracker.parentHash(pagePackage, rawText) else ""
                steps += DiagnosticStep(
                    "提取金额", merchant.isNotBlank(),
                    "¥${amountFen / 100.0} / 商户=${merchant.ifBlank { "未识别" }}" +
                        " / 内容=${goods.ifBlank { "无" }} / conf=${"%.2f".format(confidence)}"
                )
                com.azu.bookkeeper.core.CaptureLog.i(
                    context, "CAPTURE",
                    "识别成功 merchantFound=${merchant.isNotBlank()} goodsFound=${goods.isNotBlank()} " +
                        "conf=$confidence type=${billType.label} ${ScreenTextCollector.preview(rawText)}"
                )
                // 误识别仍提示用户，诊断日志不保存原文。
                if (goodsWarning) {
                    com.azu.bookkeeper.core.CaptureLog.w(
                        context, "OCR",
                        "商品名可能被误识别｜结构=${ScreenTextCollector.preview(rawText)}"
                    )
                    withContext(mainDispatcher) {
                        toast(com.azu.bookkeeper.automation.ocr.GoodsOcrAnomaly.WARNING)
                    }
                }
                record(null, rawText)
                // v1.3.1：不再用「识屏完成 · 点击确认记账」常驻通知收尾，
                // 结果统一由底部轻卡片呈现（自动入账成功 / 低置信度轻确认）
                runCatching { progress.clear() }
                withContext(mainDispatcher) {
                    onResult(
                        CaptureOutcome(
                            amountFen = amountFen,
                            merchant = merchant,
                            confidence = confidence,
                            captureType = captureType,
                            rawText = rawText,
                            packageName = pagePackage,
                            goods = goods,
                            billType = billType,
                            goodsWarning = goodsWarning,
                            parentHash = parentHash
                        )
                    )
                }
            }

            try {
                var rawText = ""

                /**
                 * v1.5.1：查该页面上次的用户标注，作为下次识别依据。
                 * 用标注的金额行重新解析金额；用途行覆盖商户；方向写入 annotationDirection。
                 * 没有标注或标注无效时原样返回，行为与旧版一致。
                 */
                suspend fun applySavedAnnotation(text: String, pkg: String, base: ScreenFields): ScreenFields {
                    if (text.isBlank()) return base
                    val saved = runCatching { annotationUseCase.findForPage(pkg, text) }.getOrNull()
                        ?: return base
                    annotationDirection = TextAnnotationPolicy.normalizeDirection(saved.direction)
                    var result = base
                    // 标注只定位，不复用历史交易数值。
                    if (result.amountFen == null && saved.amountLine.isNotBlank()) {
                        val fen = TextAnnotationPolicy.currentAmount(saved.rawText, saved.amountLine, text)
                        if (fen != null && fen > 0L) {
                            result = result.copy(amountFen = fen, confidence = maxOf(result.confidence, 0.8f))
                        }
                    }
                    // 用户标注的用途行 → 覆盖商户（备注）
                    if (saved.purposeLine.isNotBlank() && saved.purposeLine in text) {
                        result = result.copy(merchant = saved.purposeLine)
                    }
                    // v1.5.6：位置先验补充。落库标注只存「文字」，这里额外记住「第几行是什么」——
                    // 页面文案微调导致标注行文本对不上时，用历史位置兜底，逐行按已学角色再抽一次。
                    // 只在落库标注没抽到金额时才启用，避免位置先验覆盖了用户本次的明确标注。
                    val hash = PageFingerprint.of(pkg, text)
                    val lines = TextAnnotationPolicy.splitLines(text)
                    if (result.merchant.isBlank()) {
                        val purposeIndex = AnnotationPositionTracker.firstIndexOf(hash, AnnotationPositionTracker.ROLE_PURPOSE)
                            ?: AnnotationPositionTracker.firstIndexOf(hash, AnnotationPositionTracker.ROLE_GOODS)
                        val purposeLine = purposeIndex?.let { lines.getOrNull(it) }.orEmpty()
                        if (purposeLine.isNotBlank()) result = result.copy(merchant = purposeLine)
                    }
                    return result
                }

                // ---------- 阶段 1：无障碍节点读屏（主路径，不截屏、不授权、不崩） ----------
                if (channels.accessibilityServiceConnected()) {
                    runCatching { progress.showStage(CaptureProgressNotifier.Stage.RECOGNIZE) }
                    com.azu.bookkeeper.core.CaptureLog.i(context, "CAPTURE", "阶段=节点读屏")
                    val snapshot = withContext(ioDispatcher) {
                        PaymentAccessibilityService.readScreenSnapshot(visibleOnly)
                    }
                    if (snapshot != null && com.azu.bookkeeper.automation.capture.WechatReceipt.needsVisualDetail(
                            snapshot.packageName, snapshot.text)) {
                        pagePackage = snapshot.packageName
                        // 保留已读到的节点文字：截图通道不可用或失败时仍可走标注兜底，不再丢成空白失败。
                        rawText = snapshot.text
                        steps += DiagnosticStep("读屏节点", false, "微信只返回账单导航，保留文本并尝试截图兜底")
                    } else if (snapshot != null && snapshot.text.isNotBlank()) {
                        rawText = snapshot.text
                        pagePackage = snapshot.packageName
                        steps += DiagnosticStep(
                            "读屏节点", true,
                            "${snapshot.nodeCount} 个文本节点 / ${snapshot.text.length} 字 / ${snapshot.packageName}"
                        )
                        runCatching { progress.showStage(CaptureProgressNotifier.Stage.EXTRACT) }
                        if (com.azu.bookkeeper.automation.capture.BillPagePolicy.rejectScreen(pagePackage, rawText)
                        ) {
                            fail(CaptureFailReason.NOT_SINGLE_BILL, "请打开已完成的单笔账单详情再试", rawText)
                            return@read
                        }
                        val extracted = extract(rawText, parseTraceEnabled)
                        // v1.5.1：用用户上次标注兜底（金额/用途/方向）
                        val fields = applySavedAnnotation(rawText, pagePackage, extracted)
                        val amountFen = fields.amountFen
                        // v1.5.2：异常金额（空 / 负数 / 0）不能直接成功，先落到截图重识别
                        if (amountFen != null && amountFen > 0L) {
                            succeed(
                                amountFen, fields.merchant, fields.goods, fields.confidence, rawText,
                                CaptureType.ACCESSIBILITY_TEXT, fields.goodsWarning
                            )
                            return@read
                        }
                        steps += DiagnosticStep(
                            "读屏提取", false,
                            if (amountFen == null) {
                                "节点文本里没有金额候选，${ScreenTextCollector.preview(rawText)}"
                            } else {
                                "节点文本里金额异常（$amountFen 分），先截屏重识别"
                            }
                        )
                    } else {
                        steps += DiagnosticStep("读屏节点", false, "当前页面没有可读文本（自绘页面/WebView 常见）")
                    }
                } else {
                    steps += DiagnosticStep(
                        "读屏节点", false,
                        "无障碍服务未连接（设置 → 无障碍 → 少花点儿 打开后即可免截屏识屏）"
                    )
                }

                // ---------- 阶段 2：截图 OCR 兜底（需通道可用，可选） ----------
                if (channels.anyChannelReady()) {
                    runCatching { progress.showStage(CaptureProgressNotifier.Stage.CAPTURE) }
                    com.azu.bookkeeper.core.CaptureLog.i(context, "CAPTURE", "阶段=截屏兜底")
                    val before = withContext(ioDispatcher) { PaymentAccessibilityService.activeWindowKey() }
                    if (visibleOnly && before == null) {
                        fail(CaptureFailReason.NOT_SINGLE_BILL, "未能确认前台窗口，请停留在账单页重试", "")
                        return@read
                    }
                    if (before != null && pagePackage.isNotBlank() && before.first != pagePackage) {
                        fail(CaptureFailReason.NOT_SINGLE_BILL, "页面已切换，请停留在单笔账单页重试", "")
                        return@read
                    }
                    val frame = withContext(ioDispatcher) { channels.capture() }
                    val bitmap = frame.bitmap
                    if (bitmap == null) {
                        val detail = frame.attempts.joinToString("；").ifBlank { frame.detail }
                        if (rawText.isNotBlank()) {
                            // v1.5.1：读到文字但截屏也没帮上忙 → 交用户逐行标注
                            fail(
                                CaptureFailReason.EXTRACT_EMPTY,
                                "读屏与截屏都没提取到金额：$detail",
                                rawText,
                                needAnnotation = true
                            )
                        } else {
                            // v1.5.1：截图都拿不到 → 明确告诉用户该页面无法自动记账
                            // v1.6.2：保留真实失败原因（禁截屏/空白帧/无通道），
                            // 并把「为什么没跑起来」写清楚，别一律压成 OCR_EMPTY。
                            val reason = frame.reason ?: CaptureFailReason.OCR_EMPTY
                            val message = when (frame.reason) {
                                CaptureFailReason.SECURE_WINDOW ->
                                    "该页面禁止截屏（FLAG_SECURE），系统截图也是空白，无法从图片识别"
                                CaptureFailReason.BLACK_FRAME ->
                                    "读屏无文字，截到的是空白帧（系统没给到真实画面）"
                                CaptureFailReason.NO_CHANNEL, CaptureFailReason.CHANNEL_DISABLED ->
                                    "读屏无文字，截图兜底不可用：$detail"
                                CaptureFailReason.ACCESSIBILITY_NOT_CONNECTED ->
                                    "读屏无文字，无障碍截屏没成功：$detail"
                                else -> "该页面无法自动记账：$detail"
                            }
                            fail(reason, message, "", userMessage = message)
                        }
                        return@read
                    }
                    steps += DiagnosticStep("截屏（${frame.channel}）", true, frame.detail)

                    runCatching { progress.showStage(CaptureProgressNotifier.Stage.RECOGNIZE) }
                    val ipc = try {
                        withContext(ioDispatcher) { ocrIpc.recognize(bitmap) }
                    } finally {
                        runCatching { bitmap.recycle() }
                    }
                    val after = withContext(ioDispatcher) { PaymentAccessibilityService.activeWindowKey() }
                    if (before != after) {
                        fail(CaptureFailReason.NOT_SINGLE_BILL, "识别期间窗口变化，请重新识屏", "")
                        return@read
                    }
                    if (pagePackage.isBlank()) pagePackage = before?.first.orEmpty()
                    val payload = ipc.payload
                    if (payload == null) {
                        fail(CaptureFailReason.OCR_PROCESS_FAILED, ipc.error ?: "unknown", rawText)
                        return@read
                    }
                    // v1.3.16：引擎异常必须单独报。以前它和「页面真的没字」都是 0 字结果，
                    // 用户只能看到「识别到文字但没找到扣款金额」，真正原因被藏起来了。
                    if (payload.error != null) {
                        steps += DiagnosticStep("截图 OCR", false, "引擎异常：${payload.error}")
                        fail(
                            CaptureFailReason.OCR_PROCESS_FAILED,
                            "OCR 引擎异常：${payload.error}（截图 ${frame.detail}）",
                            rawText
                        )
                        return@read
                    }
                    val ocrNoText = payload.text.isBlank()
                    if (ocrNoText) {
                        steps += DiagnosticStep(
                            "截图 OCR", false,
                            "0 字（帧体检：${frame.detail}）—— 图里没识别出任何文字"
                        )
                        com.azu.bookkeeper.core.CaptureLog.w(
                            context, "CAPTURE",
                            "截图 OCR 0 字，帧体检=${frame.detail}（判断图是否空白见 CHANNEL 日志）"
                        )
                    }
                    // 同一窗口内也可能发生页面跳转，禁止将旧节点的商户与新图的金额拼成一笔。
                    if (!ocrNoText) rawText = com.azu.bookkeeper.automation.capture.WechatReceipt.prepare(pagePackage, payload.text)
                    // v1.5.1：识屏 + 截图 OCR 都没识别出任何文字 → 放弃识别，明确提醒
                    // 注意：读屏阶段可能已有文字（rawText 非空），这里只判「两路加起来是否一个字都没有」。
                    if (rawText.isBlank()) {
                        fail(CaptureFailReason.OCR_EMPTY, "该页面无法自动记账：截图后仍未识别出文字", "")
                        return@read
                    }
                    // v1.3.26：把 OCR 行坐标带进去，版面解析器才能按「居中标题行」找商户
                    val ocrExtracted = extract(rawText, parseTraceEnabled, payload.lines)
                    // v1.5.1：OCR 抽不到时，用用户上次标注兜底（OCR 文本噪声大，用 package 指纹命中才生效）
                    val ocrFields = applySavedAnnotation(rawText, pagePackage, ocrExtracted)
                    val amountFen = ocrFields.amountFen
                    // v1.5.2：截屏重识后只有正数金额才算成功；负数 / 0 与上一步「抽不到」一样
                    // 进人工标注确认，绝不让异常金额直接写进账本。
                    if (amountFen != null && amountFen > 0L) {
                        // 统一用抽取置信度做分流依据（OCR 引擎置信度只反映字符清晰度，不代表字段抽对）
                        succeed(
                            amountFen, ocrFields.merchant, ocrFields.goods, ocrFields.confidence, rawText,
                            CaptureType.PROJECTION_IMAGE, ocrFields.goodsWarning
                        )
                        return@read
                    }
                    // 有文字但抽不到 / 抽到异常金额 → 标记 needAnnotation，交给上层拉逐行标注界面确认
                    fail(
                        CaptureFailReason.EXTRACT_EMPTY,
                        (if (amountFen == null) {
                            "截图 OCR 完成但没找到金额（当前页可能不是支付结果页）"
                        } else {
                            "截图重识别后金额仍异常（$amountFen 分），请确认这一页"
                        }) + "｜结构=${ScreenTextCollector.preview(rawText)}",
                        rawText,
                        needAnnotation = true
                    )
                    return@read
                }

                // ---------- 两条路都不可用 ----------
                if (rawText.isNotBlank()) {
                    // v1.5.1：有文字但没金额 → 拉标注界面，让用户教它这一页
                    fail(CaptureFailReason.EXTRACT_EMPTY, "读到页面文字但没有金额候选", rawText,
                        needAnnotation = true)
                } else {
                    // v1.5.1：一个字都没读到 → 明确「该页面无法自动记账」
                    // v1.6.2：把每条截图通道为什么不可用写出来，并保留 NO_CHANNEL 让摇一摇
                    // 等入口能走「拉起媒体投影授权」的兜底（旧版压成 OCR_EMPTY 永远不触发）。
                    val why = runCatching { channels.unavailableSummary() }
                        .getOrDefault("截图通道不可用")
                    val detail = "该页面无法自动记账：无障碍读屏没有读到文字，截图兜底不可用（$why）"
                    fail(
                        CaptureFailReason.NO_CHANNEL,
                        detail,
                        "",
                        userMessage = "读屏无文字，截图兜底不可用：$why"
                    )
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                // 任何异常都不许逃出：抛出会让前台服务/进程崩掉
                fail(
                    CaptureFailReason.UNKNOWN,
                    "${t.javaClass.simpleName}: ${t.message}",
                    ""
                )
            }
        }
    }

    /** 重复、未确认、写库失败和截图均不能成为正样本。 */
    suspend fun recordSuccessful(outcome: CaptureOutcome) {
        if (!outcome.success || (outcome.amountFen ?: 0L) <= 0L ||
            outcome.captureType != CaptureType.ACCESSIBILITY_TEXT || outcome.packageName.isBlank() ||
            !outcome.hasReceiptEvidence) return
        val usable = outcome.merchant.trim().let { it.length >= 2 && it !in LEARN_NOISE_MERCHANTS }
        if (outcome.confidence < AUTO_LEARN_CONFIDENCE && !usable) return
        val hash = AdjacentPagePolicy.jointHash(outcome.parentHash,
            PageFingerprint.of(outcome.packageName, outcome.rawText))
        AdjacentPageTracker.rememberSample(hash, outcome.rawText)
        runCatching { manualPageLearning.record(outcome.packageName, outcome.rawText, outcome.parentHash) }
            .onFailure { Timber.w(it, "记录手动识屏页面失败") }
    }

    /** 一次分析同时拿到金额 / 商户 / 购买内容 / 置信度，避免同一段文本重复跑三遍正则。 */
    private fun extract(
        text: String,
        includeTrace: Boolean = false,
        layout: List<com.azu.bookkeeper.automation.ocr.OcrLine> = emptyList()
    ): ScreenFields {
        if (text.isBlank()) return ScreenFields()
        val analysis = runCatching { analyzer.analyze(text, includeTrace, layout) }.getOrNull()
        if (includeTrace && analysis?.trace?.isNotBlank() == true) {
            com.azu.bookkeeper.core.CaptureLog.i(context, "OCR", "解析轨迹 ${analysis.trace}")
        }
        val fallback = runCatching {
            extractor.extract(text, System.currentTimeMillis())
        }.getOrNull()
        // v1.3.29：分析器留空时，FieldExtractor 的标签兜底也可能抓到按钮/提示文案，
        // 这里同样过一遍非商户文案过滤，避免「商户：了解商品详情」被写进备注。
        val fallbackMerchant = fallback?.merchant.orEmpty()
            .takeUnless { UiChromeText.isUiChrome(it) }.orEmpty()
        return ScreenFields(
            amountFen = analysis?.amountFen ?: fallback?.amountFen,
            merchant = analysis?.merchant?.takeIf { it.isNotBlank() } ?: fallbackMerchant,
            goods = analysis?.goods.orEmpty(),
            confidence = analysis?.confidence ?: 0f,
            goodsWarning = analysis?.goodsWarning ?: false
        )
    }

    /** 构造打开表单的 Intent（带预填备注：商户 · 购买内容）。 */
    fun formIntent(amountFen: Long?, remark: String): android.content.Intent {
        val request = QuickCaptureRequest(
            entry = QuickEntry.SYSTEM_GESTURE,
            amountFen = amountFen,
            merchant = remark
        )
        return QuickCaptureLauncher.intent(context, request)
    }

    private fun resultIntent(amountFen: Long?, remark: String): android.app.PendingIntent =
        QuickCaptureLauncher.pendingIntent(
            context,
            QuickCaptureRequest(
                entry = QuickEntry.SYSTEM_GESTURE,
                amountFen = amountFen,
                merchant = remark
            ),
            REQUEST_CODE_RESULT
        )

    private fun manualEntryIntent(): android.app.PendingIntent =
        QuickCaptureLauncher.pendingIntent(
            context,
            QuickCaptureRequest(entry = QuickEntry.SYSTEM_GESTURE),
            REQUEST_CODE_FAILED
        )

    fun toast(message: String, duration: Int = Toast.LENGTH_SHORT) {
        Toast.makeText(context, message, duration).show()
    }

    private companion object {
        const val REQUEST_CODE_RESULT = 2005
        const val REQUEST_CODE_FAILED = 2006

        /** 与手动识屏真正自动入账的门槛保持一致，避免把「还要用户确认」的页面学进去。 */
        const val AUTO_LEARN_CONFIDENCE = 0.8f

        val LEARN_NOISE_MERCHANTS = setOf(
            "支付", "付款", "账单", "收款", "成功", "完成", "详情", "返回",
            "微信支付", "支付宝", "已支付", "交易成功"
        )
    }
}

/** 识屏抽出来的四个字段（内部用，不外传）。 */
private data class ScreenFields(
    val amountFen: Long? = null,
    val merchant: String = "",
    val goods: String = "",
    val confidence: Float = 0f,
    val goodsWarning: Boolean = false
)
