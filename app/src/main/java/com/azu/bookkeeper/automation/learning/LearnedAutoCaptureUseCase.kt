package com.azu.bookkeeper.automation.learning

import android.content.Context
import com.azu.bookkeeper.BuildConfig
import com.azu.bookkeeper.automation.capture.DouyinVideoFeedGuard
import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer
import com.azu.bookkeeper.automation.capture.RefundPageGuard
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy
import com.azu.bookkeeper.automation.feedback.PageFeedbackEvaluator
import com.azu.bookkeeper.automation.feedback.PageFingerprint
import com.azu.bookkeeper.automation.ocr.FieldExtractor
import com.azu.bookkeeper.automation.ocr.PaymentTextAnalyzer
import com.azu.bookkeeper.automation.ocr.UiChromeText
import com.azu.bookkeeper.automation.verify.OverlayVerifyView
import com.azu.bookkeeper.core.AutomationPause
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.composeRemark
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.CaptureType
import com.azu.bookkeeper.domain.usecase.bill.AutoRecordUseCase
import com.azu.bookkeeper.domain.usecase.feedback.MisrecordRequest
import com.azu.bookkeeper.domain.usecase.feedback.ReportMisrecordUseCase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * v1.5.0：已学习页面的自动记账旁路。
 *
 * 与主链路的职责边界：
 * - **命中条件**：页面指纹已学习 + 反馈未抑制 + 不是退款/列表页 + 金额可提取 + 冷却通过；
 * - **写库**：仍走 [AutoRecordUseCase] 单一入口，退款门禁、账本/分类/账户兜底、默认设置全部复用；
 * - **打扰控制**：不弹表单、不弹校对卡；只有真正记成功才复用现有「记下啦」成功卡，
 *   且卡片自带「记错了」→ 与主链路同一个误报反馈闭环；
 * - **失败静默**：抽不到金额 / 疑似重复 / 写库失败一律什么都不做，
 *   用户仍可像以前一样自己点识屏，不会因为自动触发失败而被弹窗打断。
 */
@Singleton
class LearnedAutoCaptureUseCase @Inject constructor(
    @ApplicationContext private val context: Context,
    private val analyzer: PaymentTextAnalyzer,
    private val extractor: FieldExtractor,
    private val autoRecord: AutoRecordUseCase,
    private val overlay: OverlayVerifyView,
    private val reportMisrecord: ReportMisrecordUseCase,
    private val pageFeedback: PageFeedbackEvaluator,
    private val learning: ManualPageLearningUseCase,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    /** 已触发过的「页面 + 金额 + 交易时间」时间戳。 */
    private val lastTriggerByKey = ConcurrentHashMap<String, Long>()

    @Volatile
    private var lastTriggerAnyAt = 0L

    private val correctionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 尝试在已学习页面上自动记账。
     *
     * @return true 表示本次确实提交了一笔（成功写库）；其余情况（未学习、被抑制、冷却中、
     *         抽不到金额、疑似重复、写库失败）都返回 false，由调用方继续按普通页面处理或直接忽略。
     */
    suspend fun tryCapture(
        packageName: String,
        rawText: String,
        parentHash: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = withContext(ioDispatcher) {
        val pkg = PaymentScreenRecognizer.normalizePackage(packageName)
        if (pkg.isBlank() || rawText.isBlank()) return@withContext false
        if (AutomationPause.isPaused(context)) return@withContext false

        if (!com.azu.bookkeeper.automation.capture.BillPagePolicy.canSubmit(
                com.azu.bookkeeper.automation.capture.WechatReceipt.classify(pkg, "", rawText), rawText, pkg
            )) return@withContext false
        if (com.azu.bookkeeper.automation.dedup.ScreenRepeatGuard.shared.skip(pkg, rawText, nowMs)) return@withContext false
        val currentHash = PageFingerprint.of(pkg, rawText)
        // v1.5.4：联判——上级页 + 当前页联合指纹命中才算学过；再校验大部分内容行一致。
        val jointHash = AdjacentPagePolicy.jointHash(parentHash, currentHash)
        val jointLearned = if (parentHash.isNotBlank()) {
            ManualPageLearningCache.isLearned(jointHash)
        } else {
            ManualPageLearningCache.isLearned(currentHash)
        }
        val contentMatch = AdjacentPagePolicy.contentMatchRatio(
            AdjacentPageTracker.sampleText(jointHash).ifBlank { AdjacentPageTracker.sampleText(currentHash) },
            rawText
        )
        if (!AdjacentPagePolicy.shouldAutoStart(jointLearned, currentHash, contentMatch)) {
            return@withContext false
        }
        val pageHash = jointHash

        // 列表页 / 退款页取哪一笔都是猜；退款另走退款管理
        if (UiChromeText.isBillListPage(rawText)) return@withContext false
        if (RefundPageGuard.shouldSkipAutoRecord(rawText)) return@withContext false
        // v1.5.4：抖音视频流里别人的订单截图即使「学过这门页面」也不能自动记账
        if (DouyinVideoFeedGuard.shouldSkip(pkg, rawText)) return@withContext false

        // 用户在这个页面点过「记错了」/ 需要确认 → 停止自动触发，交回手动入口
        val feedbackAction = runCatching { pageFeedback.actionFor(pkg, rawText, nowMs) }
            .getOrDefault(FeedbackAdaptionPolicy.Action.NONE)
        if (feedbackAction != FeedbackAdaptionPolicy.Action.NONE) return@withContext false

        val fields = extractFields(rawText, nowMs)
        val amountFen = fields.amountFen?.takeIf { it > 0L } ?: return@withContext false
        val usableMerchant = LearnedAutoCapturePolicy.isUsableMerchant(fields.merchant)
        if (fields.confidence < LearnedAutoCapturePolicy.MIN_CONFIDENCE && !usableMerchant) {
            return@withContext false
        }

        val timeKey = PaymentScreenRecognizer.transactionTimeKey(rawText)
        val triggerKey = LearnedAutoCapturePolicy.triggerKey(pageHash, amountFen, timeKey)
        if (!LearnedAutoCapturePolicy.shouldTrigger(
                nowMs = nowMs,
                lastTriggerAnyAt = lastTriggerAnyAt,
                lastTriggerForKeyAt = lastTriggerByKey[triggerKey] ?: 0L
            )
        ) {
            return@withContext false
        }

        // 先记下本次尝试，避免同一帧内容在轮询里反复走 DB / 分析
        lastTriggerAnyAt = nowMs


        // 入账事务统一核对订单号与时间，不再把 24 小时内的同价复购直接丢弃。
        // v1.5.8：先问结构判据（支付宝收款页「转账成功 + 已存入余额」不能被转出优先吞掉），
        // 未表态再退回冻结词表的 looksLikeIncome。
        val receiptDirection = if (pkg == PaymentScreenRecognizer.WECHAT)
            com.azu.bookkeeper.automation.capture.WechatReceipt.direction(rawText) else null
        val billType = when {
            receiptDirection == com.azu.bookkeeper.automation.capture.BillDirection.INCOME -> BillType.INCOME
            receiptDirection == com.azu.bookkeeper.automation.capture.BillDirection.EXPENSE -> BillType.EXPENSE
            com.azu.bookkeeper.automation.capture.TransferIncomeGuard.direction(rawText) ==
                com.azu.bookkeeper.automation.capture.BillDirection.INCOME -> BillType.INCOME
            // v1.5.9：支出强信号否决 looksLikeIncome 的误报（入账金额 / 到账金额 / 收款提醒等）
            com.azu.bookkeeper.automation.capture.TransferIncomeGuard.direction(rawText) ==
                com.azu.bookkeeper.automation.capture.BillDirection.EXPENSE -> BillType.EXPENSE
            PaymentScreenRecognizer.looksLikeIncome(rawText) -> BillType.INCOME
            else -> BillType.EXPENSE
        }
        val billId = runCatching {
            autoRecord(
                amountFen = amountFen,
                merchant = fields.merchant,
                goods = fields.goods,
                confidence = fields.confidence,
                rawText = rawText,
                captureType = CaptureType.ACCESSIBILITY_TEXT,
                billType = billType,
                sourcePackage = pkg
            )
        }.getOrNull()?.getOrNull()

        if (billId == null || billId <= 0L) {
            Timber.w("已学习页面自动记账失败 pkg=%s amount=%d", pkg, amountFen)
            return@withContext false
        }

        runCatching { learning.markAutoTriggered(pageHash, nowMs) }
        Timber.i(
            "已学习页面自动记账成功 pkg=%s amount=%d conf=%.2f billId=%d",
            pkg, amountFen, fields.confidence, billId
        )
        lastTriggerByKey[triggerKey] = nowMs
        pruneGate(nowMs)
        val remark = composeRemark(fields.merchant, fields.goods)
        runCatching {
            overlay.showSuccess(
                amountFen,
                remark,
                onMisrecord = { deleteRecordedMisrecord(billId, pkg, rawText) }
            )
        }
        true
    }

    private fun extractFields(text: String, nowMs: Long): LearnedFields {
        val analysis = runCatching { analyzer.analyze(text) }.getOrNull()
        val fallback = runCatching { extractor.extract(text, nowMs) }.getOrNull()
        // 与 LightweightCapture 一致：分析器留空时才用标签兜底，并过滤 UI 文案
        val fallbackMerchant = fallback?.merchant.orEmpty()
            .takeUnless { UiChromeText.isUiChrome(it) }.orEmpty()
        return LearnedFields(
            amountFen = analysis?.amountFen ?: fallback?.amountFen,
            merchant = analysis?.merchant?.takeIf { it.isNotBlank() } ?: fallbackMerchant,
            goods = analysis?.goods.orEmpty(),
            confidence = analysis?.confidence ?: 0f
        )
    }

    /** 成功卡点「记错了」：与主链路一致，删账 + 写负反馈。 */
    private fun deleteRecordedMisrecord(billId: Long, packageName: String, rawText: String) {
        correctionScope.launch {
            val result = runCatching {
                reportMisrecord(
                    MisrecordRequest(
                        billId = billId,
                        packageName = packageName,
                        rawText = rawText,
                        sourcePage = "learned_page_capture",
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

    private fun pruneGate(nowMs: Long) {
        if (lastTriggerByKey.size <= LearnedAutoCapturePolicy.GATE_CAPACITY) return
        val expireBefore = nowMs - LearnedAutoCapturePolicy.SAME_ITEM_COOLDOWN_MS
        lastTriggerByKey.filterValues { it < expireBefore }.keys.forEach { lastTriggerByKey.remove(it) }
        if (lastTriggerByKey.size > LearnedAutoCapturePolicy.GATE_CAPACITY) {
            val overflow = lastTriggerByKey.size - LearnedAutoCapturePolicy.GATE_CAPACITY
            lastTriggerByKey.entries
                .sortedBy { it.value }
                .take(overflow)
                .forEach { lastTriggerByKey.remove(it.key) }
        }
    }

    private data class LearnedFields(
        val amountFen: Long? = null,
        val merchant: String = "",
        val goods: String = "",
        val confidence: Float = 0f
    )
}
