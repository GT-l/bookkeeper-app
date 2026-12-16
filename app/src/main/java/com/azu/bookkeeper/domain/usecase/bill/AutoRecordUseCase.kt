package com.azu.bookkeeper.domain.usecase.bill

import com.azu.bookkeeper.core.AppError
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.composeRemark
import com.azu.bookkeeper.automation.capture.DouyinVideoFeedGuard
import com.azu.bookkeeper.automation.capture.RefundPageGuard
import com.azu.bookkeeper.automation.classify.PurposeKeywordStore
import com.azu.bookkeeper.automation.classify.PurposeTagResolver
import com.azu.bookkeeper.automation.dedup.DuplicateRules
import com.azu.bookkeeper.automation.learning.PageTextAnnotationUseCase
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.core.normalizeRemark
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillSource
import com.azu.bookkeeper.domain.model.BillType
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
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 高置信度识屏结果的**自动记账**。
 *
 * 与 [InstantBillCreator] 的区别：那个建的是金额 0 的占位单（等用户补），
 * 这里建的是**完整可用的真实账单**——识屏已经拿到金额和商户，用户不需要再动手。
 *
 * 取值优先级（每一层都有兜底，绝不因为缺配置而失败）：
 * 1. 账本：settings.defaultBookId → 默认账本 → 第一个账本；
 * 2. 分类：按商户关键词猜（餐饮/购物/交通/娱乐/医疗/生活）→ settings.defaultExpenseCategoryId
 *    → 含「其他」的分类 → 第一个支出分类（无分类时先补默认分类）；
 * 3. 账户：settings.defaultAccountId → 第一个账户 → 0（账户非必填，AddBillUseCase 已放宽）；
 * 4. 备注：商户 + 购买内容（能识别到时），格式「商户 · 购买内容」(composeRemark)。
 *
 * 写库走 [AddBillUseCase]，保证余额事务与手动记账走同一个入口（架构 N4 单一写入口）。
 */
@Singleton
class AutoRecordUseCase @Inject constructor(
    private val settings: SettingsRepository,
    private val bookRepository: BookRepository,
    private val categoryRepository: CategoryRepository,
    private val accountRepository: AccountRepository,
    private val billRepository: BillRepository,
    private val addBill: AddBillUseCase,
    private val tagRepository: TagRepository,
    private val annotations: PageTextAnnotationUseCase
) {

    suspend operator fun invoke(
        amountFen: Long,
        merchant: String,
        goods: String = "",
        confidence: Float = 1f,
        rawText: String = "",
        captureType: CaptureType = CaptureType.ACCESSIBILITY_TEXT,
        // v1.3.19：以前写死 EXPENSE，摇一摇识别到的「微信收款」也被记成支出
        billType: BillType = BillType.EXPENSE,
        // v1.4.4：识屏来源包名，首页 / 成功卡「记错了」都用它对齐页面指纹
        sourcePackage: String = ""
    ): Result<Long> {
        if (amountFen <= 0L) {
            return Result.Error(
                AppError.Validation(code = "E_AUTO_001", userMessage = "金额无效，无法自动记账")
            )
        }
        // v1.4.7：最终写入兜底。通知栏一键识屏、校对确认等旁路各自有前置守卫，
        // 但只有这里才是「所有自动入账」的单一出口——退款页在这里再挡一次，
        // 任何上游漏判都不会落成错误的收入账单。只拦自动路径（本 UseCase 全是自动），
        // 不影响用户手动在表单里选收入方向。
        if (rawText.isNotBlank() && RefundPageGuard.shouldSkipAutoRecord(rawText)) {
            return Result.Error(
                AppError.Validation(code = "E_AUTO_REFUND", userMessage = "识别到退款页面，请用资金往来 → 退款管理登记")
            )
        }
        // v1.5.4：所有自动入账的最后一道兜底——抖音视频流（别人晒的订单截图）绝不自动记账。
        // 通知栏一键识屏 / 摇一摇 / 已学习页面旁路都汇聚到这里，漏判在上游也不会落成错误账单。
        if (rawText.isNotBlank() && DouyinVideoFeedGuard.shouldSkip(sourcePackage, rawText)) {
            return Result.Error(
                AppError.Validation(code = "E_AUTO_DOUYIN_FEED", userMessage = "识别到抖音视频页面，不作为你的订单记账")
            )
        }
        val bookId = resolveBookId()
        if (bookId <= 0L) {
            return Result.Error(
                AppError.Validation(code = "E_VALID_002", userMessage = "请先创建一个账本")
            )
        }
        // v1.5.3：用途匹配优先用标注页选过的标签，其次匹配用户自己建的标签名。
        // 匹配不到时行为与旧版完全一致（关键词 → 默认分类 → 其他）。
        val purposeTag = resolvePurposeTag(bookId, sourcePackage, rawText, merchant, goods)
        // v1.5.4：标注页选的「软件现有用途（分类）」——页面没有提示词时直接用它归类。
        val annotatedCategoryId = if (sourcePackage.isBlank() || rawText.isBlank()) 0L else runCatching {
            annotations.findForPage(sourcePackage, rawText)?.purposeTagId ?: 0L
        }.getOrDefault(0L)
        val categoryId = resolveCategoryId(
            bookId, merchant, goods, rawText, purposeTag, annotatedCategoryId
        )
        val accountId = resolveAccountId(bookId)

        val bill = Bill(
            bookId = bookId,
            billType = billType,
            amountFen = amountFen,
            categoryId = categoryId,
            tagIds = purposeTag?.let { listOf(it.tagId) } ?: emptyList(),
            accountFrom = accountId,
            billTime = DateTimeUtils.nowMillis(),
            remark = composeRemark(merchant, goods),
            source = BillSource.AUTO_CAPTURE,
            captureType = captureType,
            ocrConfidence = confidence,
            ocrRawText = rawText.take(500),
            sourcePackage = sourcePackage,
            verifyStatus = VerifyStatus.AUTO_PASSED
        )
        return addBill(bill)
    }

    /**
     * 疑似重复查询：近 [DUPLICATE_WINDOW_MILLIS] 内是否有「同商户 + 同金额」的一笔。
     *
     * 命中后**不丢弃、不自动写库**，交给上层弹轻确认让用户决定（用户要求）。
     * 商户为空 / 金额非正 / 查库异常一律返回 null（宁可不提示，也不能卡住记账）。
     *
     * 用既有的 [BillRepository.findByTimeRange] 在内存里比对，而不是新增一条 DAO 查询：
     * 24 小时的账单量（通常几十到几百条）对内存过滤毫无压力，却省掉一次 schema 相关的改库风险。
     */
    /** 同一笔旧账单只提示一次：避免反复识别同一页面时每笔都被判重复。 */
    private val hintedBillIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    suspend fun findRecentDuplicate(amountFen: Long, merchant: String): DuplicateHint? {
        val hit = findRecentDuplicateBill(amountFen, merchant) ?: return null
        // 同一笔旧账单只提醒一次；金额不同、商户不同都算新的，不受影响
        if (!hintedBillIds.add(hit.billId)) return null
        return DuplicateHint(
            billId = hit.billId,
            amountFen = hit.amountFen,
            remark = hit.remark,
            billTime = hit.billTime
        )
    }

    /**
     * v1.5.0：只判断「近 24 小时是否已有同商户同金额」，**不消费**一次性提醒状态。
     *
     * 已学习页面的自动触发是静默旁路，不能占用主链路的「只提醒一次」额度，
     * 否则同一笔被提示过一次后，后续再访问该页面会失去重复保护而重复入账。
     */
    suspend fun hasRecentDuplicate(amountFen: Long, merchant: String): Boolean =
        findRecentDuplicateBill(amountFen, merchant) != null

    private suspend fun findRecentDuplicateBill(amountFen: Long, merchant: String): Bill? {
        val name = merchant.normalizeRemark()
        // v1.3.2：金额无效 / 商户泛化 → 键退化，必须直接放行，不能判重复
        if (!DuplicateRules.isValidPair(amountFen, name)) return null
        val bookId = resolveBookId()
        if (bookId <= 0L) return null
        val now = System.currentTimeMillis()
        val bills = runCatching {
            billRepository.findByTimeRange(bookId, now - DUPLICATE_WINDOW_MILLIS, now).getOrNull()
        }.getOrNull().orEmpty()
        return bills.filter { bill ->
            bill.amountFen == amountFen && DuplicateRules.merchantMatches(bill.remark, name)
        }.maxByOrNull { it.billTime }
    }

    private suspend fun resolveBookId(): Long {
        val preferred = runCatching { settings.defaultBookId.first() }.getOrDefault(0L)
        if (preferred > 0L) return preferred
        val fromDefault = runCatching { bookRepository.findDefault() }.getOrNull()?.getOrNull()?.bookId ?: 0L
        if (fromDefault > 0L) return fromDefault
        return runCatching { bookRepository.observeAll().first().firstOrNull()?.bookId ?: 0L }
            .getOrDefault(0L)
    }

    private suspend fun resolvePurposeTag(
        bookId: Long,
        sourcePackage: String,
        rawText: String,
        merchant: String,
        goods: String
    ): Tag? {
        val tags = runCatching { tagRepository.observeByBook(bookId).first() }
            .getOrDefault(emptyList())
        if (tags.isEmpty()) return null
        val preferred = if (sourcePackage.isBlank() || rawText.isBlank()) "" else runCatching {
            annotations.findForPage(sourcePackage, rawText)?.purposeTagName.orEmpty()
        }.getOrDefault("")
        val text = listOf(merchant, goods, rawText).joinToString("\n")
        // v1.5.6：文字双向优化——正向标签名 + 反向用户标注喂过的关键词两路投票。
        // matchBidirectional 内部已包含 preferred 最高优先，单向 match 的旧语义完全保留。
        val learned = PurposeKeywordStore.allKeywords()
        return PurposeTagResolver.matchBidirectional(tags, text, preferred, learned)
    }

    private suspend fun resolveCategoryId(
        bookId: Long,
        merchant: String,
        goods: String,
        rawText: String,
        purposeTag: Tag?,
        annotatedCategoryId: Long = 0L
    ): Long {
        var categories = runCatching {
            categoryRepository.observeByBook(bookId, CategoryKind.EXPENSE).first()
        }.getOrDefault(emptyList())
        if (categories.isEmpty()) {
            runCatching { categoryRepository.ensureDefaults(bookId) }
            categories = runCatching {
                categoryRepository.observeByBook(bookId, CategoryKind.EXPENSE).first()
            }.getOrDefault(emptyList())
        }
        // 1) v1.5.4：页面没有提示词可代表用途时，直接用标注页选的「软件现有用途（分类）」。
        //    这是用户明确教过这一页的结果，优先级高于标签 / 关键词推断。
        if (annotatedCategoryId > 0L && categories.any { it.categoryId == annotatedCategoryId }) {
            return annotatedCategoryId
        }
        // 2) v1.5.3：用途标签 → 用户同标签账单最近用过的分类（最贴近用户自己的口径）
        if (purposeTag != null) {
            val byName = PurposeTagResolver.categoryIdByName(
                purposeTag.name, categories.map { it.categoryId to it.name }
            )
            if (byName != null && categories.any { it.categoryId == byName }) return byName
            val fromHistory = runCatching {
                billRepository.findRecentCategoryIdByTag(bookId, purposeTag.tagId).getOrNull()
            }.getOrNull()
            if (fromHistory != null && fromHistory > 0L && categories.any { it.categoryId == fromHistory }) {
                return fromHistory
            }
        }
        // 2) v1.5.3：商户 / 商品 / 页面原文一起做关键词归类。
        // 旧版只看 merchant，订单页常把「瑞幸咖啡 · 生椰拿铁」写在商品行而商户为空，
        // 结果直接落「其他」。现在三处文本都参与，仍只按用户已有分类名粗匹配。
        val categoryText = listOf(merchant, goods, rawText).joinToString("\n")
        guessCategoryName(categoryText)?.let { guess ->
            categories.firstOrNull { it.name.contains(guess) }?.let { return it.categoryId }
        }
        // 3) 用户设置的默认支出分类
        val preferred = runCatching { settings.defaultExpenseCategoryId.first() }.getOrDefault(0L)
        categories.firstOrNull { it.categoryId == preferred }?.let { return it.categoryId }
        // 4) 「其他」→ 第一个
        return categories.firstOrNull { it.name.contains("其他") }?.categoryId
            ?: categories.firstOrNull()?.categoryId
            ?: 0L
    }

    private suspend fun resolveAccountId(bookId: Long): Long {
        val preferred = runCatching { settings.defaultAccountId.first() }.getOrDefault(0L)
        val accounts = runCatching { accountRepository.observeAll(bookId).first() }
            .getOrDefault(emptyList())
        return accounts.firstOrNull { it.accountId == preferred }?.accountId
            ?: accounts.firstOrNull()?.accountId
            ?: 0L
    }

    /** 商户名 → 支出分类名（只做粗粒度归类，用户事后可改）。 */
    private fun guessCategoryName(merchant: String): String? {
        if (merchant.isBlank()) return null
        return when {
            CATERING.any { it in merchant } -> "餐饮"
            SHOPPING.any { it in merchant } -> "购物"
            TRANSPORT.any { it in merchant } -> "交通"
            FUN.any { it in merchant } -> "娱乐"
            MEDICAL.any { it in merchant } -> "医疗"
            LIVING.any { it in merchant } -> "生活"
            else -> null
        }
    }

    private companion object {
        /** 疑似重复的回溯窗口：24 小时（跨零点也认，避免半夜前后两笔漏判）。 */
        const val DUPLICATE_WINDOW_MILLIS = 24L * 60 * 60 * 1000

        val CATERING = listOf(
            "餐", "饭", "食", "咖啡", "奶茶", "茶", "火锅", "烧烤", "面", "粉", "饺",
            "肯德基", "麦当劳", "星巴克", "瑞幸", "蜜雪", "喜茶", "奈雪", "汉堡", "寿司",
            "烘焙", "小吃", "外卖", "饿了么", "美团外卖"
        )
        val SHOPPING = listOf(
            "超市", "便利", "商场", "百货", "购物", "旗舰店", "专营店", "店",
            "淘宝", "天猫", "京东", "拼多多", "唯品会"
        )
        val TRANSPORT = listOf("滴滴", "打车", "出租", "地铁", "公交", "高铁", "火车", "加油", "停车", "航空", "机票")
        val FUN = listOf("电影", "游戏", "娱乐", "KTV", "音乐", "视频", "网吧", "剧本", "密室")
        val MEDICAL = listOf("药", "医院", "诊所", "体检", "口腔", "眼科")
        val LIVING = listOf("话费", "宽带", "流量", "电费", "水费", "燃气", "物业", "快递")
    }
}

/** 疑似重复命中信息：展示给用户「什么时候记过一笔同样的」。 */
data class DuplicateHint(
    val billId: Long,
    val amountFen: Long,
    val remark: String,
    val billTime: Long
)
