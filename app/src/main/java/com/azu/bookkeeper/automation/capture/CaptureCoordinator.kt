package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.classify.AccountFallbackPolicy
import com.azu.bookkeeper.automation.classify.CategoryKeywordGuesser
import com.azu.bookkeeper.automation.classify.ClassificationRuleEngine
import com.azu.bookkeeper.automation.classify.PurposeKeywordStore
import com.azu.bookkeeper.automation.classify.PurposeTagResolver
import com.azu.bookkeeper.automation.dedup.CaptureEventPruner
import com.azu.bookkeeper.automation.dedup.ReceiptMatch
import com.azu.bookkeeper.data.local.db.dao.receiptDecision
import com.azu.bookkeeper.automation.dedup.PruneCaptureEventsUseCase
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy
import com.azu.bookkeeper.automation.learning.PageTextAnnotationUseCase
import com.azu.bookkeeper.automation.ocr.ConfidenceCalculator
import com.azu.bookkeeper.automation.ocr.ExtractedFields
import com.azu.bookkeeper.automation.ocr.FieldExtractor
import com.azu.bookkeeper.automation.ocr.OcrEngine
import com.azu.bookkeeper.automation.ocr.PaymentTextAnalyzer
import com.azu.bookkeeper.automation.receiver.SmsSummary
import com.azu.bookkeeper.automation.receiver.TimeSource
import com.azu.bookkeeper.automation.verify.VerificationController
import com.azu.bookkeeper.core.Constants
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.core.composeRemark
import com.azu.bookkeeper.core.normalizeRemark
import com.azu.bookkeeper.data.local.datastore.AutomationSettingsDataStore
import com.azu.bookkeeper.data.local.db.DatabaseSpaceReclaimer
import com.azu.bookkeeper.data.local.db.dao.BillDao
import com.azu.bookkeeper.data.local.db.dao.CaptureDao
import com.azu.bookkeeper.data.local.db.entity.CaptureEventEntity
import com.azu.bookkeeper.data.local.file.EncryptedFileDataSource
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillSource
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.CaptureCandidate
import com.azu.bookkeeper.domain.model.CaptureEventStatus
import com.azu.bookkeeper.domain.model.CaptureType
import com.azu.bookkeeper.domain.model.CategoryKind
import com.azu.bookkeeper.domain.model.Tag
import com.azu.bookkeeper.domain.model.VerifyStatus
import com.azu.bookkeeper.domain.repository.AccountRepository
import com.azu.bookkeeper.domain.repository.BillRepository
import com.azu.bookkeeper.domain.repository.BookRepository
import com.azu.bookkeeper.domain.repository.CategoryRepository
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.domain.repository.TagRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 三路 / 四路捕获汇流中心（主架构 §5.6 + 增量 §2.6）。
 *
 * 职责：eventId 幂等 → 字段抽取（图像走 OCR，文本源直读）→ 规则分类 → 六因子置信度 →
 * 去重 → 高分自动入账 / 低分进校对队列。所有写库统一经 BillRepository 事务入口。
 */
@Singleton
class CaptureCoordinator @Inject constructor(
    private val captureDao: CaptureDao,
    private val billDao: BillDao,
    private val ocrEngine: OcrEngine,
    private val extractor: FieldExtractor,
    private val analyzer: PaymentTextAnalyzer,
    private val confidence: ConfidenceCalculator,
    private val classifier: ClassificationRuleEngine,
    private val pruneEvents: PruneCaptureEventsUseCase,
    private val reclaimSpace: DatabaseSpaceReclaimer,
    private val verifier: VerificationController,
    private val billRepository: BillRepository,
    private val bookRepository: BookRepository,
    private val categoryRepository: CategoryRepository,
    private val accountRepository: AccountRepository,
    private val settings: SettingsRepository,
    private val tagRepository: TagRepository,
    private val annotations: PageTextAnnotationUseCase,
    private val automationSettings: AutomationSettingsDataStore,
    private val encryptedFiles: EncryptedFileDataSource,
    private val json: Json,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    suspend fun onCapture(event: CaptureEvent) = withContext(ioDispatcher) {
        // 1) eventId 幂等：同一捕获事件重复投递只处理一次
        val screen = event.captureType == CaptureType.ACCESSIBILITY_TEXT || event.captureType == CaptureType.PROJECTION_IMAGE
        val repeats = com.azu.bookkeeper.automation.dedup.ScreenRepeatGuard.shared
        if (screen && (AlipayHomeGuard.matches(event.packageName, event.rawText) ||
                repeats.skip(event.packageName, event.rawText, System.currentTimeMillis()))) return@withContext
        if (captureDao.findByEventId(event.eventId) != null) return@withContext

        // v1.3.22 问题五方案 E：新事件到来时按 24h 节流清理终态事件，防止事件表只增不减。
        // v1.3.27：删行不等于文件变小（腾出的页进了 freelist），真删到了行才顺带回收一次空间。
        val pruned = runCatching { pruneEvents() }.getOrDefault(false)
        if (pruned) {
            // runCatching 的 lambda 推断不出 suspend 返回值类型（T-v1.3.27 CI 编译失败点），
            // 这里显式 try/catch：回收失败绝不能让本笔入账中断。
            try {
                // 注意：这里是 reclaim()，不是 invoke()——回收器没有 operator invoke
                reclaimSpace.reclaim()
            } catch (e: Exception) {
                Timber.w(e, "数据库空间回收失败，下次清理再试")
            }
        }

        // 2) 落库捕获事件（PENDING 非终态）
        // v1.3.22 问题五方案 A：raw_text 全量落库是数据库膨胀主因，截断到与账单同一口径。
        // 内存中 event.rawText 仍是完整值，字段抽取 / 去重不受影响。
        captureDao.insert(
            CaptureEventEntity(
                eventId = event.eventId,
                captureType = event.captureType.code,
                rawText = CaptureEventPruner.boundedRawText(event.rawText),
                imagePath = event.imagePath,
                billTime = event.billTime,
                status = CaptureEventStatus.PENDING.code
            )
        )

        val bookId = settings.defaultBookId.first().takeIf { it > 0L }
            ?: bookRepository.findDefault().getOrNull()?.bookId
            ?: return@withContext

        // v1.3.8：提现 / 充值 / 零钱通·余额宝划转 —— 钱只在自有账户之间搬家，
        // 记成支出会把总支出翻倍。这里不入账，只给一张轻提示说明「已跳过」，
        // 避免用户以为识屏又失效了。
        // v1.4.8：不再限定 ACCESSIBILITY_TEXT——通知链路过去没传 direction，
        // 默认 EXPENSE 会静默记成支出；现在所有捕获源统一在入口拦 NEUTRAL。
        if (CaptureAdmissionPolicy.isInternalTransfer(event)) {
            captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
            runCatching { verifier.notifyInternalTransfer(event.sceneType) }
            Timber.d("internal transfer skipped eventId=%d scene=%s", event.eventId, event.sceneType)
            return@withContext
        }

        // v1.5.4：抖音视频流门禁——别人晒的订单截图带「实付 / 订单号」，冻结词表会判 SUCCESS，
        // 但用户在刷视频不是在付款。这里在写库前整轮拦掉，不发通知、不建单。
        if (DouyinVideoFeedGuard.shouldSkip(event.packageName, event.rawText)) {
            captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
            Timber.d("douyin video feed skipped eventId=%d pkg=%s", event.eventId, event.packageName)
            return@withContext
        }
        val accounts = accountRepository.observeAll(bookId).first()
        val threshold = automationSettings.ocrThreshold.first()

        // 3) 字段抽取：短信源读结构化摘要（不再跑正则）；图像源走 OCR；其余文本源直读
        val isSms = event.captureType == CaptureType.SMS
        // v1.6.0：支付中间页（收银台 / 确认付款）一律不记账。钱还没扣走就先记一笔，
        // 等成功页、账单页再各记一笔，就是用户反馈的「同一单记三次」。
        if (!isSms && PaymentEntryGuard.isEntryLike(event.rawText)) {
            captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
            Timber.d("payment entry page skipped eventId=%d", event.eventId)
            return@withContext
        }
        val timeSource = event.timeSource
        var fields: ExtractedFields
        // 短信解析已按银行简称 + 卡尾精配出账户 ID，必须透传，避免多卡用户记错账户（QA F-04）。
        val smsAccountId: Long
        val ocrResult = if (isSms) {
            val (parsedFields, parsedAccountId) = fieldsFromSmsSummary(event.rawText)
            fields = parsedFields
            smsAccountId = parsedAccountId
            null // 文本源 OCR 因子取满值
        } else if (event.imagePath.isNotBlank()) {
            val result = ocrEngine.recognizeFromFile(event.imagePath)
            fields = extractor.extract(result.rawText, fallbackTime = event.billTime.takeIf { it > 0L })
            smsAccountId = 0L
            result
        } else {
            fields = extractor.extract(event.rawText, fallbackTime = event.billTime.takeIf { it > 0L })
            smsAccountId = 0L
            null
        }

        // v1.3.6：成功页字段残缺时，用收银台阶段缓存的金额/商户补齐（「即将支付 → 支付完成」）
        if (fields.amountFen == null && event.pendingAmountFen > 0L) {
            fields = fields.copy(amountFen = event.pendingAmountFen)
        }
        if (fields.merchant.isBlank() && event.pendingMerchant.isNotBlank()) {
            fields = fields.copy(merchant = event.pendingMerchant)
        }

        // v1.3.14：账单时间优先用页面上的交易时间（支付时间 / 转账时间 / 下单时间…）。
        //
        // 这是「抖音订单页重复记账」的根因：订单页会反复触发事件，
        // 旧逻辑把 billTime 落成**识屏时刻**，同一笔每次识屏的时间都不同 →
        // 去重键（时间 + 金额 + 备注）每次都不同 → 去重完全失效，同一订单记好几笔。
        // 页面时间固定，同一笔反复识别会落到同一个去重键上。
        val screenTime = runCatching {
            ReceiptTimeResolver.transactionTimeKey(event.rawText)
        }.getOrNull().orEmpty()
        val screenTimeMillis = if (screenTime.isNotBlank()) {
            runCatching { DateTimeUtils.parseFlexible(screenTime) }.getOrNull()
        } else {
            null
        }
        if (screenTimeMillis != null) {
            fields = fields.copy(billTime = screenTimeMillis)
        }
        // 退款不是新交易：冻结词表把「已到账 / 已存入零钱」当收入词，退款到账页会命中，
        // 在方向转 BillType 的唯一汇流点挡住，转人工引导去「资金往来 → 退款管理」登记。
        if (RefundPageGuard.shouldSkipAutoRecord(event.rawText)) {
            captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
            verifier.notifyRefundSkipped()
            Timber.d("refund page skipped, not a new income eventId=%d", event.eventId)
            return@withContext
        }
        // v1.7.10：零钱提现 / 零钱充值 / 零钱通·余额宝划转只换账户不改变资产。
        // 冻结词表只认「零钱提现」这类完整词，真机提现帧常只读到「提现 + 到账银行卡 + 金额」，
        // 识别器给不出 NEUTRAL，于是从这条链路按支出落库（实测 2722.40 被记成支出）。
        if (InternalTransferGuard.shouldSkipAutoRecord(event.packageName, event.rawText)) {
            captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
            runCatching { verifier.notifyInternalTransfer(event.sceneType) }
            Timber.d("internal transfer page skipped eventId=%d pkg=%s", event.eventId, event.packageName)
            return@withContext
        }

        // 方向：收款类转账/红包记收入，其余记支出。
        // v1.4.8（C-05）：冻结文件 directionOf 不检查 NEGATIVE，退款页仍可能给 INCOME；
        // 在方向 → BillType 的唯一汇流点再问一次 RefundPageGuard，非 null 即作废方向。
        // 上面的 shouldSkipAutoRecord 已经会提前返回，这里是防新增调用点绕过门禁的第二道保险。
        val direction = RefundPageGuard.directionOverride(event.rawText)
            // v1.5.8：冻结词表「转账成功」转出优先，支付宝收款页（收款方视角）被误判支出。
            // 这里在唯一汇流点用结构判据覆盖，双方视角共存时返回 null 保持原判。
            ?: (if (event.packageName == PaymentScreenRecognizer.WECHAT) WechatReceipt.direction(event.rawText) else null)
            ?: TransferIncomeGuard.direction(event.rawText)
            ?: if (event.direction == BillDirection.INCOME.name) {
                BillDirection.INCOME
            } else {
                BillDirection.EXPENSE
            }
        if (direction == BillDirection.NEUTRAL) {
            captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
            verifier.notifyRefundSkipped()
            Timber.d("refund page skipped at direction gate eventId=%d", event.eventId)
            return@withContext
        }
        val billType = if (direction == BillDirection.INCOME) {
            BillType.INCOME
        } else {
            BillType.EXPENSE
        }

        // v1.3.1 统一两条识别链路：自动识屏过去只用 FieldExtractor，摇一摇用
        // PaymentTextAnalyzer + FieldExtractor，同一页面两条路会抽到不同商户/备注。
        // 现在都用同一个 analyzer 择优，并把展示备注统一写成「商户 · 购买内容」——
        // 这也让去重键与摇一摇写出的账单备注一致，跨链路重复才会被识别出来。
        // v1.3.8：转账 / 红包统一加场景前缀。红包页抽到的「商户」常是
        // 「恭喜发财，大吉大利」这类祝福语，直接当备注会得到一笔看不懂的账；
        // 加前缀后是「微信红包 · 张三」，既说清来源又保留对方昵称。
        val displayRemark: String = withScenePrefix(
            if (!isSms && event.rawText.isNotBlank()) {
                val traceOn = runCatching {
                    automationSettings.parseTraceEnabled.first()
                }.getOrDefault(false)
                val analysis = runCatching {
                    analyzer.analyze(event.rawText, includeTrace = traceOn, layout = event.ocrLines)
                }.getOrNull()
                if (analysis != null && analysis.trace.isNotBlank()) {
                    Timber.i("parse trace: %s", analysis.trace)
                }
                if (analysis != null) {
                    val bestMerchant = analysis.merchant.takeIf { it.isNotBlank() } ?: fields.merchant
                    fields = fields.copy(
                        amountFen = analysis.amountFen ?: fields.amountFen,
                        merchant = bestMerchant
                    )
                    composeRemark(bestMerchant, analysis.goods)
                } else {
                    composeRemark(fields.merchant, "")
                }
            } else {
                composeRemark(fields.merchant, "")
            },
            event.sceneType
        )

        // 4) 分类（账户映射复用同一份 accounts）；短信精配账户优先级高于通用 matcher 猜测
        val baseRuleHit = classifier.classify(
            merchant = fields.merchant,
            rawText = if (isSms) "" else event.rawText,
            packageName = event.packageName,
            accounts = accounts,
            accountHint = fields.accountHint
        )
        val ruleHit = if (smsAccountId > 0L) baseRuleHit.copy(accountId = smsAccountId) else baseRuleHit

        // v1.5.4：订单用途识别。标注页选的用途现在是「软件里现有的分类」，
        // 页面没有提示词可归类时直接用它；仍保留标签匹配作为「已知标签名」的补充。
        // v1.5.4：页面没有提示词时，优先用标注页选过的分类（按 id 直接用），
        // 关键词规则命中时仍以规则为准；这一步只补「未知用途」的缺口。
        val savedAnnotation = if (event.packageName.isBlank() || event.rawText.isBlank()) null else runCatching {
            annotations.findForPage(event.packageName, event.rawText)
        }.getOrNull()
        val annotatedCategoryId = savedAnnotation?.purposeTagId?.takeIf { it > 0L } ?: 0L
        val purposeTags = runCatching { tagRepository.observeByBook(bookId).first() }
            .getOrDefault(emptyList())
        val purposeText = listOf(fields.merchant, displayRemark, event.rawText).joinToString("\n")
        val purposeTag = PurposeTagResolver.matchBidirectional(
            purposeTags, purposeText, savedAnnotation?.purposeTagName.orEmpty(),
            PurposeKeywordStore.allKeywords()
        )

        // 5) 六因子置信度：文本源（读屏/通知/短信）OCR 因子取 1.0
        // v1.3.0：页面识别明确为「支付成功页」时给加成——读屏链路已用 className /
        // 完成态文案确认了页面类型，比只看 OCR 六因子更可靠。加成不绕过 QA F-02 的
        // 分类/账户硬约束，只让字段齐全的支付结果更容易自动入账。
        //
        // v1.3.11：加成按页面类型分级，且只要求「金额有效」。
        // 收款 / 转账页面天然没有商户名（钱就是转给某个人），旧逻辑商户因子 0 分、
        // 加成只有 0.05 → 总分卡在 0.75 以下，每笔都进确认队列；用户不点就等于「识别不出来」。
        // 现在：成功页 +0.20、账单详情页 +0.10，读屏已确认页面类型时不再要求商户名。
        val textSource = isSms || event.imagePath.isBlank()
        val amountOk = (fields.amountFen ?: 0L) > 0L
        val screenBonus = when {
            !textSource || !amountOk -> 0f
            event.screenType == PaymentScreen.SUCCESS.name -> 0.20f
            event.screenType == PaymentScreen.DETAIL.name -> 0.10f
            else -> 0f
        }
        // v1.4.8（S-04）：转账 / 红包天然没有商户名，商户因子恒 0。
        // 展示备注（displayRemark）已带「微信转账 · 张三」这类场景前缀，
        // 仅当前缀后确实有对方昵称时才参与商户因子，避免只有前缀的低质量页凑分。
        val confidenceMerchant = SceneMerchantPolicy.merchantForConfidence(
            fields.merchant, displayRemark
        )
        val confidenceFields = if (confidenceMerchant != fields.merchant) {
            fields.copy(merchant = confidenceMerchant)
        } else {
            fields
        }
        val score = (confidence.calculate(
            result = ocrResult,
            fields = confidenceFields,
            ruleHit = ruleHit,
            textSource = textSource,
            timeSource = timeSource,
            businessTag = event.businessTag
        ) + screenBonus).coerceIn(0f, 1f)

        // v1.3.11：读屏识别到金额但账户没映射上时（微信零钱、Apple 账单这类页面不写付款方式），
        // 用账本第一个账户兜底。否则 invalidBillFields 恒为 true，每一笔都被丢进确认队列，
        // 用户不操作就表现为「识别不出来」。
        // v1.4.8：账户兜底改为来源感知（AccountFallbackPolicy，纯函数）。
        // - 短信：优先 BankAccountMapper 精配结果；精配失败时单账户兜底、多账户转人工，避免多卡记错；
        // - 读屏 / 通知 / 截图：单账户无条件兜底；多账户优先微信零钱 / 支付宝余额，
        //   匹配不到就返回 null 转校对，不再拿「账本第一个账户」静默入账。
        // 账户为空时 invalidBillFields 仍为 true，保持既有「转校对」语义，不会丢账。
        val resolvedAccountId: Long? = when {
            !amountOk -> null
            // 短信只认精配账户；精配失败时由策略决定单账户兜底 / 多账户转人工，
            // 不采用分类器按通用商户文本猜出来的账户。
            isSms -> smsAccountId.takeIf { it > 0L }
                ?: AccountFallbackPolicy.resolve(
                    captureType = event.captureType,
                    packageName = event.packageName,
                    smsAccountId = smsAccountId,
                    accounts = accounts
                )
            ruleHit.accountId > 0L -> ruleHit.accountId
            else -> AccountFallbackPolicy.resolve(
                captureType = event.captureType,
                packageName = event.packageName,
                smsAccountId = smsAccountId,
                accounts = accounts
            )
        }

        // 不把支出模板套到微信收款，也不能沿用其他账本或已删除的分类。
        val kind = if (billType == BillType.INCOME) CategoryKind.INCOME else CategoryKind.EXPENSE
        val preferredCategory = if (annotatedCategoryId > 0L || ruleHit.categoryId > 0L) {
            val categories = categoryRepository.observeByBook(bookId, kind).first()
            listOf(annotatedCategoryId, ruleHit.categoryId).firstOrNull { id ->
                id > 0L && categories.any { it.categoryId == id }
            }
        } else null
        val candidate = CaptureCandidate(
            eventId = event.eventId,
            bookId = bookId,
            captureType = event.captureType,
            packageName = event.packageName,
            rawText = event.rawText,
            amountFen = fields.amountFen,
            billType = billType,
            merchant = displayRemark,
            billTime = fields.billTime,
            categoryId = preferredCategory
                // v1.6.2：规则库只有 categoryId>0 的规则才算命中，种子通用词（滴滴/高德/美团…）
                // 全是 0，导致打车等订单直落默认「其他支出」。这里与手动识屏共用关键词归类。
                ?: keywordCategoryId(
                    bookId,
                    kind,
                    purposeText
                ).takeIf { it > 0L }
                ?: purposeTag?.let {
                    categoryIdForPurposeTag(
                        bookId, it,
                        kind
                    )
                }.takeIf { it != null && it > 0L }
                ?: fallbackCategoryId(
                    bookId,
                    kind
                ).takeIf { it > 0L },
            tagIds = purposeTag?.let { listOf(it.tagId) } ?: emptyList(),
            accountId = resolvedAccountId,
            imagePath = event.imagePath,
            ocrConfidence = ocrResult?.confidence ?: 1f,
            finalScore = score
        )

        // v1.7.9：同一订单 OCR 帧文本微变会绕过服务层文本 hash 指纹并发提交——
        // 一帧自动落库成功、另一帧被 DB 判疑似重复又弹「要记下这一笔吗」确认卡（抖音实测复现）。
        // 这里维护进程内「刚自动落库的订单键」：近 3 分钟刚落库过的订单不再弹重复确认卡。
        val autoKey = orderLedgerKey(event.packageName, event.rawText, candidate.amountFen, candidate.billTime)
        suspend fun prompt(duplicate: Boolean = false) {
            val lastAutoAt = recentAutoBillKeys[autoKey] ?: 0L
            if (System.currentTimeMillis() - lastAutoAt < AUTO_PROMPT_SUPPRESS_MS) {
                captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
                deleteCaptureFile(event.imagePath, "already_auto_recorded")
                Timber.d("suppress prompt: same order just auto recorded key=%s", autoKey)
                return
            }
            if (screen && !repeats.claimPrompt(bookId, event.packageName, event.rawText, System.currentTimeMillis())) {
                captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
                deleteCaptureFile(event.imagePath, "repeated_prompt")
                return
            }
            captureDao.markStatus(event.eventId, CaptureEventStatus.LOW_CONFIDENCE.code)
            verifier.requestVerify(candidate, duplicate)
        }
        val pageAction = verifier.pageAction(candidate)
        if (pageAction == FeedbackAdaptionPolicy.Action.SUPPRESS) {
            captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
            deleteCaptureFile(event.imagePath, "feedback_suppressed")
            return@withContext
        }
        val bill = buildBill(candidate, bookId)
        // 7) 强制校对：字段缺失 / 分数不足 / 分类或账户无效 → 低置信度队列；否则自动入账。
        // categoryId<=0 的候选即使分数达标也绝不能直接建单，否则会产生「无分类账单」（QA F-02）；
        // 交由校对弹窗让用户选择分类 / 账户，符合 PRD 22.10「未命中归其他支出并弹窗校对」。
        // v1.4.7+（短信暂存）：短信封顶阈值——结构化摘要无 OCR 误差，商户兜底串导致
        // 分类因子 0 分时典型得分 0.725，用默认 0.75 会每笔转人工。取更宽松的 0.70，
        // 与用户配置的阈值取较小值（用户若主动调低到 0.5 仍以用户为准）。
        val effectiveThreshold = if (isSms) minOf(threshold, Constants.SMS_AUTO_THRESHOLD_CAP) else threshold
        val invalidBillFields = (candidate.categoryId ?: 0L) <= 0L || (candidate.accountId ?: 0L) <= 0L
        val requireConfirmation = pageAction == FeedbackAdaptionPolicy.Action.REQUIRE_CONFIRM
        if (candidate.needsVerification || score < effectiveThreshold || invalidBillFields || requireConfirmation) {
            val window = if (amountOk) automationSettings.receiptSmsWindowMs() else null
            val match = if (window != null) billDao.receiptDecision(bill, window) else ReceiptMatch.Decision.NEW
            if (match == ReceiptMatch.Decision.SAME) {
                captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
                deleteCaptureFile(event.imagePath, "dedup_discarded")
            } else {
                prompt(duplicate = match == ReceiptMatch.Decision.REVIEW)
            }
            return@withContext
        }

        // v1.7.10：同页重复入账。红包 / 转账领取页没有交易时间，billTime 落成识屏时刻，
        // 订单键（含分钟）每次不同、ReceiptMatch 也按时间比对不上，离开页面几分钟再回来
        // 就再记一笔（实测红包 66.00 在 13:18:35 与 13:22:04 各记一次）。
        // 对「页面无交易时间」的自动入账加一道与时间无关的冷却键，见 DuplicateAutoRecordGuard。
        val recordKey = if (screenTimeMillis == null) {
            DuplicateAutoRecordGuard.key(event.packageName, candidate.amountFen, displayRemark)
        } else {
            null
        }
        if (DuplicateAutoRecordGuard.shouldSkip(recordKey, System.currentTimeMillis())) {
            captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
            deleteCaptureFile(event.imagePath, "duplicate_auto_record")
            Timber.d("suppress duplicate auto record key=%s", recordKey)
            return@withContext
        }

        // 高分候选只在入账事务内检查一次。重复时静默丢弃，同额存疑仍交给用户确认。
        when (val result = billRepository.addWithBalanceTx(
            bill = bill,
            sourceEventId = event.eventId,
            terminalStatus = CaptureEventStatus.CONSUMED_AUTO
        )) {
            is Result.Success -> {
                val nowMs = System.currentTimeMillis()
                recentAutoBillKeys[autoKey] = nowMs
                if (recentAutoBillKeys.size > 128) {
                    recentAutoBillKeys.entries.removeIf { nowMs - it.value > AUTO_PROMPT_SUPPRESS_MS }
                }
                DuplicateAutoRecordGuard.markRecorded(recordKey, nowMs)
                // 终态清理：自动入账成功后截图缓存不再需要，删除加密文件并丢弃内存候选中的路径
                deleteCaptureFile(candidate.imagePath, "auto_bill_created")
                // v1.3.1：高分自动入账后给一次轻打扰成功反馈（3 秒自消），不再「什么都不说」
                // v1.4.2：把候选与 billId 一起交给提示卡，用户点「记错了」时可直接删单并回灌反馈
                verifier.notifyRecorded(candidate, result.data)
                Timber.d("auto bill created id=%d score=%.2f", result.data, score)
            }
            is Result.Error -> {
                if (result.error.code == ReceiptMatch.DUPLICATE) {
                    captureDao.markStatus(event.eventId, CaptureEventStatus.DISCARDED.code)
                    deleteCaptureFile(event.imagePath, "dedup_race")
                    return@withContext
                }
                prompt(duplicate = result.error.code == ReceiptMatch.UNCERTAIN)
            }
            Result.Loading -> Unit
        }
    }

    /**
     * 终态后清理加密截图缓存（自动入账成功 / 去重丢弃）。
     * 仅删除文件、不改 DB schema；内存候选中的 imagePath 已在调用前不再被引用。
     * 删除失败只记 Timber 日志不抛异常，避免影响主流程。
     * LOW_CONFIDENCE / 校对中路径不调用本方法，保留文件供校对弹窗看图；
     * 校对终态（USER_CORRECTED / DISCARDED）的删除由 VerificationController 负责。
     */
    private suspend fun deleteCaptureFile(imagePath: String, reason: String) {
        if (imagePath.isBlank()) return
        val deleted = encryptedFiles.deleteFile(imagePath)
        Timber.d(
            "capture image cleanup deleted=%b reason=%s path=%s",
            deleted, reason, imagePath
        )
    }

    /**
     * 短信摘要 → 字段：完全跳过正则，直接读结构化字段（增量 §2.3）。
     * 返回 Pair(fields, accountId)：accountId 为短信解析阶段按银行简称 + 卡尾精配出的账户，
     * 必须透传给分类结果，避免多卡用户「B 卡扣款记到 A 卡」（QA F-04）。
     */
    private fun fieldsFromSmsSummary(rawText: String): Pair<ExtractedFields, Long> = runCatching {
        val summary = json.decodeFromString(SmsSummary.serializer(), rawText)
        val fields = ExtractedFields(
            amountFen = summary.amountFen.takeIf { it > 0L },
            merchant = summary.merchant,
            billTime = summary.billTime.takeIf { it > 0L },
            accountHint = ""
        )
        fields to (summary.acct.takeIf { it > 0L } ?: 0L)
    }.getOrDefault(ExtractedFields() to 0L)

    /**
     * 场景前缀（v1.3.8）：只给转账 / 红包加，商户付款保持商户名不动。
     * 备注本身已含前缀时不重复叠加。
     */
    private fun withScenePrefix(remark: String, sceneType: String): String {
        val scene = runCatching { PaymentScene.valueOf(sceneType) }.getOrNull() ?: return remark
        val prefix = PaymentScreenRecognizer.remarkPrefix(scene)
        if (prefix.isBlank()) return remark
        if (remark.isBlank()) return prefix
        if (remark.contains(prefix)) return remark
        return composeRemark(prefix, remark)
    }

    /**
     * v1.6.2：按页面文字粗归类（交通 / 餐饮 / 购物…）→ 用户现有分类。
     * 与 [com.azu.bookkeeper.domain.usecase.bill.AutoRecordUseCase] 共用
     * [CategoryKeywordGuesser] 词表，避免「手动识屏能归交通、自动识屏全落其他支出」。
     * 分类不存在或文本不匹配时返回 0，由后续标签 / 默认分类兜底。
     */
    private suspend fun keywordCategoryId(
        bookId: Long,
        kind: CategoryKind,
        text: String
    ): Long {
        val guess = CategoryKeywordGuesser.guess(text) ?: return 0L
        var categories = runCatching {
            categoryRepository.observeByBook(bookId, kind).first()
        }.getOrDefault(emptyList())
        if (categories.isEmpty()) {
            runCatching { categoryRepository.ensureDefaults(bookId) }
            categories = runCatching {
                categoryRepository.observeByBook(bookId, kind).first()
            }.getOrDefault(emptyList())
        }
        return categories.firstOrNull { it.name.contains(guess.categoryKeyword) }?.categoryId ?: 0L
    }

    /**
     * v1.3.2：规则没命中分类时也必须给候选一个可用分类。
     * 否则低置信度轻卡片点「记一笔」会在 VerificationController.submitDecision 里
     * 因 categoryId<=0 被拒，表现为「点了没记录、也没有任何提示」。
     */
    private suspend fun fallbackCategoryId(
        bookId: Long,
        kind: CategoryKind = CategoryKind.EXPENSE
    ): Long {
        val preferred = runCatching {
            if (kind == CategoryKind.INCOME) settings.defaultIncomeCategoryId.first()
            else settings.defaultExpenseCategoryId.first()
        }.getOrDefault(0L)
        var categories = runCatching {
            categoryRepository.observeByBook(bookId, kind).first()
        }.getOrDefault(emptyList())
        if (categories.isEmpty()) {
            runCatching { categoryRepository.ensureDefaults(bookId) }
            categories = runCatching {
                categoryRepository.observeByBook(bookId, kind).first()
            }.getOrDefault(emptyList())
        }
        return categories.firstOrNull { it.categoryId == preferred }?.categoryId
            ?: categories.firstOrNull { it.name.contains("其他") }?.categoryId
            ?: categories.firstOrNull()?.categoryId
            ?: 0L
    }

    /**
     * v1.5.3：用途标签 → 分类。先用标签名对齐用户自建分类，再用同标签历史账单的分类。
     * 任一环节失败都返回 0，让上层继续走默认 / 其他分类兜底。
     */
    private suspend fun categoryIdForPurposeTag(
        bookId: Long,
        tag: Tag,
        kind: CategoryKind
    ): Long {
        val categories = runCatching { categoryRepository.observeByBook(bookId, kind).first() }
            .getOrDefault(emptyList())
        if (categories.isEmpty()) return 0L
        val byName = PurposeTagResolver.categoryIdByName(
            tag.name, categories.map { it.categoryId to it.name }
        )
        if (byName != null && categories.any { it.categoryId == byName }) return byName
        val fromHistory = runCatching {
            billRepository.findRecentCategoryIdByTag(bookId, tag.tagId).getOrNull()
        }.getOrNull() ?: 0L
        return fromHistory.takeIf { it > 0L && categories.any { category -> category.categoryId == it } } ?: 0L
    }

    /** 高分候选 → 自动账单（verifyStatus=auto_passed，source=auto_capture）。 */
    private fun buildBill(candidate: CaptureCandidate, bookId: Long): Bill {
        val now = System.currentTimeMillis()
        return Bill(
            bookId = bookId,
            billType = candidate.billType,
            amountFen = candidate.amountFen ?: 0L,
            categoryId = candidate.categoryId ?: 0L,
            tagIds = candidate.tagIds,
            accountFrom = candidate.accountId ?: 0L,
            billTime = candidate.billTime ?: now,
            remark = candidate.merchant,
            source = BillSource.AUTO_CAPTURE,
            captureType = candidate.captureType,
            captureImagePath = candidate.imagePath,
            ocrConfidence = candidate.ocrConfidence,
            ocrRawText = com.azu.bookkeeper.automation.dedup.ReceiptMatch.boundedText(candidate.rawText, MAX_RAW_TEXT_LENGTH),
            // v1.4.3：落来源包名，供首页「又记错了！」对齐页面指纹
            sourcePackage = candidate.packageName,
            verifyStatus = VerifyStatus.AUTO_PASSED,
            createAt = now,
            updateAt = now
        )
    }

    private fun orderLedgerKey(pkg: String, rawText: String, amountFen: Long?, billTime: Long?): String {
        val oid = com.azu.bookkeeper.automation.dedup.ReceiptMatch.ids(rawText).firstOrNull()
        return if (!oid.isNullOrBlank()) "$pkg|oid:$oid"
        else "$pkg|amt:${amountFen ?: 0L}|min:${(billTime ?: 0L) / 60_000L}"
    }

    private companion object {
        const val MAX_RAW_TEXT_LENGTH = 2000
        /** 同一订单刚自动落库后，抑制重复确认卡的时间窗（防并发微变帧一帧落库一帧弹卡）。 */
        const val AUTO_PROMPT_SUPPRESS_MS = 180_000L
        val recentAutoBillKeys = java.util.concurrent.ConcurrentHashMap<String, Long>()
    }
}
