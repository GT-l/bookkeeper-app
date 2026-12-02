package com.azu.bookkeeper.automation.feedback

import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.Action
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.FeedbackRecord
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.PageStats
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.SUPPRESS_MS
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.confidencePenalty
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.evaluate
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.fold
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * v1.4.2 模块级闭环测试：把 [PageFingerprint] 产出的真实页指纹喂给 [FeedbackAdaptionPolicy]，
 * 验证「识别 → 用户纠错 → 分层处置 → 抑制 → 观察期恢复」整条链路，而不是只测单个函数。
 */
class FeedbackLoopModuleTest {

    private val pkg = "com.azu.wallet"
    private val t0 = 1_800_000_000_000L

    @Test
    fun `同页先误报触发抑制抑制期仍抑制七天后观察期三次正确恢复`() {
        // 同一页面：金额与订单号都变了，指纹必须不变，反馈才落得到同一页。
        val pageText = "支付成功\n实付 ¥12.34\n交易单号 4200001234567890\n2026-12-02 12:34"
        val pageHash = PageFingerprint.of(pkg, pageText)
        val samePageOtherNumbers = "支付成功\n实付 ¥99.99\n交易单号 1111111111111111\n2027-01-03 09:05"
        assertEquals(pageHash, PageFingerprint.of(pkg, samePageOtherNumbers))

        var stats = PageStats()
        // 5 次识别，其中 3 次误报；顺序保证第 5 次才达到 60% 阈值。
        listOf(false, true, false, true, true).forEachIndexed { i, wrong ->
            stats = update(stats, wrong, t0 + i.toLong())
        }
        assertEquals(5, stats.total)
        assertEquals(3, stats.wrong)
        assertEquals(Action.SUPPRESS, evaluate(stats, t0 + 5L))
        assertEquals(t0 + 4L + SUPPRESS_MS, stats.suppressedUntilMs)

        // 抑制期内再识别：仍然硬抑制；末尾连续 3 次误报会按规则 2 续期，这是预期行为。
        val during = t0 + 100L
        stats = update(stats, true, during)
        assertEquals(Action.SUPPRESS, evaluate(stats, during))
        assertEquals(6, stats.total)
        assertEquals(4, stats.wrong)
        assertEquals(during + SUPPRESS_MS, stats.suppressedUntilMs)

        // 7 天到期，进入观察期：旧误报不再一票否决，转人工确认。
        val expiry = stats.suppressedUntilMs
        stats = update(stats, false, expiry)
        assertEquals(Action.REQUIRE_CONFIRM, evaluate(stats, expiry))
        assertEquals(expiry, stats.suppressedUntilMs)

        stats = update(stats, false, expiry + 1L)
        assertEquals(Action.REQUIRE_CONFIRM, evaluate(stats, expiry + 1L))

        // 第 3 次正确：清掉抑制并归零重新学习，恢复 NONE。
        stats = update(stats, false, expiry + 2L)
        assertEquals(Action.NONE, evaluate(stats, expiry + 2L))
        assertEquals(0, stats.total)
        assertEquals(0, stats.wrong)
        assertEquals(emptyList<Boolean>(), stats.recent)
        assertEquals(0L, stats.suppressedUntilMs)
        assertEquals(0f, confidencePenalty(stats), 0f)
    }

    @Test
    fun `不同页面反馈互不污染`() {
        val payHash = PageFingerprint.of(pkg, "支付成功 实付 ¥12.34")
        val refundHash = PageFingerprint.of(pkg, "账单详情 退款成功 ¥12.34")
        assertNotEquals(payHash, refundHash)

        val records = listOf(
            FeedbackRecord(payHash, true, t0 + 1L),
            FeedbackRecord(refundHash, false, t0 + 2L),
            FeedbackRecord(payHash, true, t0 + 3L),
            FeedbackRecord(refundHash, false, t0 + 4L),
            FeedbackRecord(payHash, true, t0 + 5L)
        )
        val folded = fold(records, t0 + 5L)

        assertEquals(2, folded.size)
        assertEquals(Action.SUPPRESS, evaluate(folded[payHash]!!, t0 + 5L))
        assertEquals(Action.NONE, evaluate(folded[refundHash]!!, t0 + 5L))
        assertEquals(3, folded[payHash]!!.wrong)
        assertEquals(0, folded[refundHash]!!.wrong)
        assertEquals(t0 + 5L + SUPPRESS_MS, folded[payHash]!!.suppressedUntilMs)
        assertEquals(0L, folded[refundHash]!!.suppressedUntilMs)

        // 支付页被抑制后，退款页在更晚的时间依然是 NONE，不受牵连。
        val later = t0 + SUPPRESS_MS + 1L
        assertEquals(Action.SUPPRESS, evaluate(folded[payHash]!!, later))
        assertEquals(Action.NONE, evaluate(folded[refundHash]!!, later))
    }

    @Test
    fun `DAO聚合的fold与逐条update结果一致`() {
        val hashA = PageFingerprint.of(pkg, "支付成功 实付 ¥12.34")
        val hashB = PageFingerprint.of(pkg, "转账成功 收款方 张三")
        val records = listOf(
            FeedbackRecord(hashA, true, t0 + 4L),
            FeedbackRecord(hashB, false, t0 + 1L),
            FeedbackRecord(hashA, false, t0 + 2L),
            FeedbackRecord(hashB, true, t0 + 5L),
            FeedbackRecord(hashA, true, t0 + 3L),
            FeedbackRecord(hashB, false, t0 + 6L)
        )
        val folded = fold(records, t0 + 6L)

        var manualA = PageStats()
        records.filter { it.pageHash == hashA }.sortedBy { it.timeMs }.forEach {
            manualA = update(manualA, it.wrong, it.timeMs)
        }
        var manualB = PageStats()
        records.filter { it.pageHash == hashB }.sortedBy { it.timeMs }.forEach {
            manualB = update(manualB, it.wrong, it.timeMs)
        }

        assertEquals(manualA, folded[hashA])
        assertEquals(manualB, folded[hashB])
        assertEquals(listOf(false, true, true), folded[hashA]!!.recent)
        assertEquals(listOf(false, true, false), folded[hashB]!!.recent)
    }
}
