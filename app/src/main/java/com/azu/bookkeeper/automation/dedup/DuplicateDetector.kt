package com.azu.bookkeeper.automation.dedup

import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.core.normalizeRemark
import com.azu.bookkeeper.domain.model.CaptureCandidate
import com.azu.bookkeeper.domain.model.CaptureType
import com.azu.bookkeeper.domain.model.DedupKey
import com.azu.bookkeeper.domain.repository.BillRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 双路 / 多源去重（主架构 §5.3 + 增量 §2.4）：
 * - 精确键 buildKey：bookId + 秒级时间 + 金额 + 账户 + 归一化备注，内存 LRU 优先零成本命中；
 * - 容差键 isDuplicateWithTolerance：仅短信源启用，回查 Room ±N 秒窗口，键刻意不含 remark。
 */
@Singleton
class DuplicateDetector @Inject constructor(
    private val billRepository: BillRepository
) {

    private val recentKeys = ArrayDeque<String>()
    private val seen = HashSet<String>()
    /** v1.3.27：无交易时间页面的「同屏指纹 → 首次出现时间」。 */
    private val recentPages = LinkedHashMap<String, Long>()
    private val mutex = Mutex()

    /** 精确去重键（与 Bill.dedupKey 语义一致，备注归一化）。 */
    fun buildKey(candidate: CaptureCandidate): String {
        val seconds = DateTimeUtils.dedupSecond(candidate.billTime ?: 0L)
        return "${candidate.bookId}|$seconds|${candidate.amountFen ?: 0L}|" +
            "${candidate.accountId ?: 0L}|${candidate.merchant.normalizeRemark()}"
    }

    /** 单元格内存去重：命中返回 true 并记录；首次调用返回 false。 */
    suspend fun isDuplicate(key: String): Boolean = mutex.withLock {
        if (key in seen) {
            true
        } else {
            seen.add(key)
            recentKeys.addLast(key)
            if (recentKeys.size > MAX_RECENT_KEYS) {
                seen.remove(recentKeys.removeFirst())
            }
            false
        }
    }

    suspend fun isDuplicate(candidate: CaptureCandidate): Boolean = isDuplicate(buildKey(candidate))

    /**
     * 三层去重（QA F-03 修复）：
     * 1) 内存精确键（进程内零成本命中）；
     * 2) **库级精确键回查（所有捕获源）**：解决进程重启、内存 LRU 淘汰后重复建单；
     * 3) 时间窗回查：短信源 ±toleranceSec（键不含 remark，跨源商户名不同是常态）；
     *    非短信源 ±2s 小窗口，覆盖「读屏 12:00:00.9 / 通知 12:00:01.1」跨秒边界，
     *    但要求备注一致，防止短时间内同额同账户的两笔真实消费被误合并。
     *
     * 查询失败（DB 异常 / 单元测试 relaxed mock 返回 null）一律用 runCatching 兜底为「未命中」，
     * 去重失败不阻断写入，写入侧事务仍保证原子性。
     */
    suspend fun isDuplicateWithTolerance(
        candidate: CaptureCandidate,
        toleranceSec: Long = 0L
    ): Boolean {
        // v1.3.2：金额抽不到 / 商户只是页面标题时，去重键会退化成同一个值，
        // 表现为「触发一次后每笔都重复」。这类候选一律放行，宁可漏判也不误挡记账。
        val remark = candidate.merchant.normalizeRemark()
        if (!DuplicateRules.isValidPair(candidate.amountFen, remark)) return false
        // 上面的 guard 已保证非空，这里显式解包成 Long 供 DAO 精确查询使用
        val amount = candidate.amountFen ?: return false
        if (isDuplicate(candidate)) return true

        // 2) 库级精确键回查：所有源，含归一化备注，不会误合并
        val exactDbHit = runCatching {
            billRepository.findDuplicate(toDedupKey(candidate)).getOrNull()
        }.getOrNull()
        if (exactDbHit != null) return true

        // 3) 时间窗回查
        val isSms = candidate.captureType == CaptureType.SMS
        val windowSec = if (isSms) toleranceSec else CROSS_SOURCE_WINDOW_SEC
        if (windowSec <= 0L) return false
        val time = candidate.billTime ?: return false
        val accountId = candidate.accountId ?: 0L
        val windowMs = windowSec * 1000L
        val windowHit = runCatching {
            billRepository.findDuplicateInTimeRange(
                bookId = candidate.bookId,
                amountFen = amount,
                accountFrom = accountId,
                startMillis = time - windowMs,
                endMillis = time + windowMs
            ).getOrNull()
        }.getOrNull() ?: return false
        // 短信源：键不含 remark，命中即判重复（沿用增量 §2.4 设计）
        if (isSms) return true
        // 非短信源：金额 / 账户 / 商户三元组严格一致才算重复（SQL 已过滤，这里再兜一层，
        // 防止 mock / 未来 DAO 改动引入「金额不同也命中」的回归）
        if (windowHit.amountFen != amount) return false
        if (windowHit.accountFrom != accountId) return false
        return DuplicateRules.merchantMatches(windowHit.remark, remark)
    }

    /**
     * 第四层（v1.3.35）：同一订单跨界面去重——只按「金额 + 交易时间」，不看备注 / 账户。
     *
     * 真机场景：付款时（收银台）→ 付款结束（成功页，billTime 是识屏时刻）→ 回看订单
     * （账单详情，billTime 是页面支付时间），同一笔被识别三次。成功页与详情页的商户名、
     * 账户抽取不稳定，上面的精确键 / 三元组都漏判。这里查库后用 [AmountTimeDedup] 比对，
     * 备注不确定也能命中。
     *
     * 复用既有 [BillRepository.findByTimeRange] + 内存过滤，不新增 DB 接口 / schema；
     * 窗口内若有多笔同额真实消费，调用方会走校对分支让用户排查，不会静默吞掉。
     * 查询异常一律兜底「未命中」，去重失败不阻断写入。
     */
    suspend fun isSameAmountTimeDuplicate(candidate: CaptureCandidate): Boolean {
        val amount = candidate.amountFen ?: return false
        val time = candidate.billTime ?: return false
        if (amount <= 0L || time <= 0L) return false
        val (start, end) = AmountTimeDedup.queryRange(time)
        val rows = runCatching {
            billRepository.findByTimeRange(candidate.bookId, start, end).getOrNull()
        }.getOrNull() ?: return false
        return rows.any { bill ->
            // v1.4.8（S-05）：同源 5s、跨源 60s；查询仍用 60s 范围，逐行按来源收窄。
            val sameSource = bill.captureType == candidate.captureType
            AmountTimeDedup.isSameBill(
                bill.amountFen,
                bill.billTime,
                amount,
                time,
                AmountTimeDedup.windowFor(sameSource)
            )
        }
    }

    /**
     * 第五层（v1.6.0）：同一付款 App 的「跨页面同一单」去重。
     *
     * 真机场景（支付宝）：支付页面 → 支付成功页 → 账单详情页，同一笔订单被记三次。
     * 上面几层都要求「时间贴近」：成功页没有页面时间时 billTime 是识屏时刻，
     * 账单详情页是页面支付时间，同源 5s 窗口根本盖不住；用户隔几分钟再点开账单页更会漏判。
     *
     * 判据：同一账本 + 同一付款 App 包名 + 同金额 + 同收支类型，且账单时间落在
     * [PaymentOrderSession.SESSION_WINDOW_MS] 窗口内。只对支付宝 / 微信 / 云闪付生效，
     * 消费 App 订单页与普通记账不参与，避免扩大误伤面。
     *
     * 误伤防护：调用方看到新一轮收银台（ENTRY）会记录起点 [PaymentOrderSession.onEntry]；
     * 起点之前创建的旧账单不再算「这一单」，所以用户连续两笔同额支付不会被吞。
     */
    suspend fun isSameOrderAcrossPages(candidate: CaptureCandidate): Boolean {
        val amount = candidate.amountFen ?: return false
        val time = candidate.billTime ?: return false
        val pkg = PaymentScreenRecognizer.normalizePackage(candidate.packageName)
        if (amount <= 0L || time <= 0L || pkg.isBlank()) return false
        if (!PaymentOrderSession.isPaymentApp(pkg)) return false
        val windowMs = PaymentOrderSession.SESSION_WINDOW_MS
        val rows = runCatching {
            billRepository.findByTimeRange(candidate.bookId, time - windowMs, time + windowMs).getOrNull()
        }.getOrNull() ?: return false
        val entryAt = PaymentOrderSession.lastEntryAt(pkg)
        return rows.any { bill ->
            if (bill.amountFen != amount) return@any false
            if (bill.billType != candidate.billType) return@any false
            if (PaymentScreenRecognizer.normalizePackage(bill.sourcePackage) != pkg) return@any false
            // 新一轮支付已开始：这之前的账单属于上一单，不能拿来挡当前这一笔
            if (entryAt > 0L && bill.createAt < entryAt) return@any false
            kotlin.math.abs(bill.billTime - time) <= windowMs
        }
    }

    /**
     * 第四层：无交易时间页面的「同屏守卫」（v1.3.27）。
     *
     * 只由调用方在**页面读不到交易时间**时调用——那种页面的 billTime 是识屏时刻，
     * 精确键每扫一次都不同，同一笔会被记成多笔。这里按「金额 + 商户 + 场景」在
     * [SamePageGuard.WINDOW_MS] 内判同一屏；超窗自动放行，不长期压制。
     *
     * 指纹为空（金额 / 商户缺失）一律不判重，避免退化成「同金额即重复」。
     */
    suspend fun isSamePageRepeat(
        signature: String,
        nowMillis: Long = System.currentTimeMillis(),
        windowMs: Long = SamePageGuard.WINDOW_MS
    ): Boolean = mutex.withLock {
        if (signature.isEmpty()) return@withLock false
        val previousAt = recentPages[signature]
        val blocked = SamePageGuard.shouldBlock(previousAt, nowMillis, windowMs)
        if (!blocked) {
            // 只保留首次出现时间：反复扫到也只延长到窗口边界，不无限续期
            recentPages[signature] = nowMillis
            if (recentPages.size > SamePageGuard.MAX_TRACKED) {
                val expireBefore = nowMillis - windowMs
                recentPages.entries.removeAll { it.value < expireBefore }
            }
        }
        blocked
    }

    /** 供领域层重用的精确键构造（避免两处字符串拼接漂移）。 */
    fun toDedupKey(candidate: CaptureCandidate): DedupKey = DedupKey(
        bookId = candidate.bookId,
        billTime = DateTimeUtils.truncateToSecond(candidate.billTime ?: 0L),
        amountFen = candidate.amountFen ?: 0L,
        accountFrom = candidate.accountId ?: 0L,
        remark = candidate.merchant.normalizeRemark(),
        billType = candidate.billType,
        accountTo = 0L
    )

    private companion object {
        const val MAX_RECENT_KEYS = 2000
        /** 非短信源跨秒边界容差（秒）：读屏与通知捕获同一笔付款可能落在相邻两秒。 */
        const val CROSS_SOURCE_WINDOW_SEC = 2L
    }
}
