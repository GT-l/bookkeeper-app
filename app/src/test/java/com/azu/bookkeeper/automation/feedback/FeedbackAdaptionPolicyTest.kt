package com.azu.bookkeeper.automation.feedback

import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.Action
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.FeedbackRecord
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.MIN_SAMPLES
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.PageStats
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.SUPPRESS_MS
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.STALE_MS
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.WINDOW_SIZE
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.confidencePenalty
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.evaluate
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.expire
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.fold
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.4.2：滑动窗口 + 分层处置 + 可恢复策略的单测（JUnit4，纯函数断言）。 */
class FeedbackAdaptionPolicyTest {

    @Test
    fun `样本不足不判`() {
        var s = PageStats()
        s = update(s, true, 1L)
        s = update(s, true, 2L)
        assertEquals(2, s.total)
        assertEquals(2, s.recent.size)
        assertEquals(Action.NONE, evaluate(s, 3L))
    }

    @Test
    fun `窗口六成误报抑制`() {
        var s = PageStats()
        listOf(true, false, true, false, true).forEachIndexed { i, wrong ->
            s = update(s, wrong, i.toLong() + 1L)
        }
        assertEquals(5, s.recent.size)
        assertEquals(3, s.wrong)
        assertEquals(Action.SUPPRESS, evaluate(s, 6L))
        assertEquals(5L + SUPPRESS_MS, s.suppressedUntilMs)
    }

    @Test
    fun `连续三次误报抑制`() {
        var s = PageStats()
        listOf(true, true, true).forEachIndexed { i, wrong ->
            s = update(s, wrong, i.toLong() + 1L)
        }
        assertEquals(Action.SUPPRESS, evaluate(s, 4L))
        assertEquals(3L + SUPPRESS_MS, s.suppressedUntilMs)
    }

    @Test
    fun `三成误报转确认`() {
        var s = PageStats()
        listOf(true, false, false, true, false, false, true, false, false, false)
            .forEachIndexed { i, wrong -> s = update(s, wrong, i.toLong() + 1L) }
        assertEquals(3, s.wrong)
        assertEquals(0.3f, s.recent.count { it }.toFloat() / s.recent.size, 0.0001f)
        assertEquals(Action.REQUIRE_CONFIRM, evaluate(s, 11L))
        assertEquals(0L, s.suppressedUntilMs)
    }

    @Test
    fun `低误报不动作`() {
        var s = PageStats()
        listOf(true, false, false, false, false, false, false, false, false, false)
            .forEachIndexed { i, wrong -> s = update(s, wrong, i.toLong() + 1L) }
        assertEquals(Action.NONE, evaluate(s, 11L))
    }

    @Test
    fun `抑制期强制抑制且不被正确样本提前续期`() {
        val now = 1_000_000L
        val s = PageStats(
            recent = listOf(false, false, false),
            suppressedUntilMs = now + 1_000L
        )
        assertEquals(Action.SUPPRESS, evaluate(s, now))
        val next = update(s, false, now + 10L)
        assertEquals(s.suppressedUntilMs, next.suppressedUntilMs)
        assertEquals(Action.SUPPRESS, evaluate(next, now + 10L))
    }

    @Test
    fun `抑制到期且最近三次正确则恢复`() {
        var s = PageStats()
        val t0 = 10_000L
        listOf(true, false, true, false, true).forEachIndexed { i, wrong ->
            s = update(s, wrong, t0 + i)
        }
        assertEquals(Action.SUPPRESS, evaluate(s, t0 + 5L))
        val expiry = s.suppressedUntilMs

        s = update(s, false, expiry)
        assertEquals(Action.REQUIRE_CONFIRM, evaluate(s, expiry))

        s = update(s, false, expiry + 1L)
        assertEquals(Action.REQUIRE_CONFIRM, evaluate(s, expiry + 1L))

        s = update(s, false, expiry + 2L)
        assertEquals(Action.NONE, evaluate(s, expiry + 2L))
        assertEquals(0, s.total)
        assertEquals(0, s.recent.size)
        assertEquals(0L, s.suppressedUntilMs)
    }

    @Test
    fun `抑制到期但仍有误报则继续抑制`() {
        var s = PageStats()
        listOf(true, true, true).forEachIndexed { i, wrong ->
            s = update(s, wrong, i.toLong() + 1L)
        }
        val expiry = s.suppressedUntilMs
        s = update(s, true, expiry)
        assertEquals(Action.SUPPRESS, evaluate(s, expiry))
        assertEquals(expiry + SUPPRESS_MS, s.suppressedUntilMs)
    }

    @Test
    fun `窗口只保留二十条而累计计数继续增长`() {
        var s = PageStats()
        repeat(25) { i -> s = update(s, i % 2 == 0, i.toLong() + 1L) }
        assertEquals(25, s.total)
        assertEquals(WINDOW_SIZE, s.recent.size)
    }

    @Test
    fun `STALE到期清零统计`() {
        val now = 1_000_000L
        val stale = PageStats(
            total = 5,
            wrong = 3,
            recent = listOf(true, true, true),
            lastEventAtMs = now - STALE_MS
        )
        assertEquals(PageStats(), expire(stale, now))
    }

    @Test
    fun `时钟回拨按刚发生过处理且不产生负数`() {
        val s = PageStats(
            total = 5,
            wrong = 3,
            recent = listOf(true, true, true),
            lastEventAtMs = 1_000L
        )
        assertEquals(s, expire(s, 500L))
        assertEquals(s, expire(s, 1_000L))
        assertEquals(PageStats(), expire(s, 1_000L + STALE_MS))
    }

    @Test
    fun `惩罚单调不减且封顶零点三`() {
        fun penalty(wrongCount: Int, total: Int): Float =
            confidencePenalty(PageStats(recent = List(total) { it < wrongCount }))

        val p1 = penalty(1, 10)
        val p2 = penalty(3, 10)
        val p3 = penalty(6, 10)
        val p4 = penalty(10, 10)
        assertTrue(p1 < p2)
        assertTrue(p2 < p3)
        assertTrue(p3 < p4)
        assertTrue(p1 >= 0f)
        assertEquals(0.3f, p4, 0.0001f)
        assertTrue(p4 <= 0.3f)
    }

    @Test
    fun `惩罚样本不足返回零`() {
        assertEquals(0f, confidencePenalty(PageStats()), 0f)
        assertEquals(0f, confidencePenalty(PageStats(recent = listOf(true, true))), 0f)
    }

    @Test
    fun `fold多页面独立聚合`() {
        val t = 100L
        val records = listOf(
            FeedbackRecord("pageA", true, t + 1L),
            FeedbackRecord("pageB", false, t + 2L),
            FeedbackRecord("pageA", true, t + 3L),
            FeedbackRecord("pageB", false, t + 4L),
            FeedbackRecord("pageA", true, t + 5L)
        )
        val folded = fold(records, t + 5L)
        assertEquals(2, folded.size)
        assertEquals(3, folded["pageA"]!!.total)
        assertEquals(2, folded["pageB"]!!.total)
        assertEquals(Action.SUPPRESS, evaluate(folded["pageA"]!!, t + 5L))
        assertEquals(Action.NONE, evaluate(folded["pageB"]!!, t + 5L))
    }

    @Test
    fun `fold按时间升序折叠`() {
        val records = listOf(
            FeedbackRecord("p", true, 3L),
            FeedbackRecord("p", false, 1L),
            FeedbackRecord("p", true, 2L)
        )
        val folded = fold(records, 3L)
        assertEquals(listOf(false, true, true), folded["p"]!!.recent)
    }

    @Test
    fun `所有判定方法均为纯函数不改状态`() {
        val s = PageStats(
            total = 3,
            wrong = 3,
            recent = listOf(true, true, true),
            lastEventAtMs = 9L
        )
        val snapshot = s.copy()
        assertEquals(Action.SUPPRESS, evaluate(s, 10L))
        confidencePenalty(s)
        expire(s, 10L)
        update(s, false, 10L)
        assertEquals(snapshot, s)
    }

    @Test
    fun `阈值边界零点六与零点三`() {
        val at06 = PageStats(recent = listOf(true, true, true, false, false))
        assertEquals(Action.SUPPRESS, evaluate(at06, 10L))

        val at03 = PageStats(recent = List(10) { it < 3 })
        assertEquals(Action.REQUIRE_CONFIRM, evaluate(at03, 10L))

        val below03 = PageStats(recent = List(11) { it < 3 })
        assertEquals(Action.NONE, evaluate(below03, 10L))
    }

    @Test
    fun `recency权重让旧误报被冲淡`() {
        val oldWrongs = PageStats(recent = listOf(true, true, true) + List(10) { false })
        assertEquals(Action.NONE, evaluate(oldWrongs, 10L))
        val freshWrongs = PageStats(recent = listOf(true, true, true))
        assertEquals(Action.SUPPRESS, evaluate(freshWrongs, 10L))
    }

    @Test
    fun `MIN_SAMPLES边界`() {
        assertEquals(MIN_SAMPLES, 3)
        assertEquals(Action.NONE, evaluate(PageStats(recent = listOf(true, true)), 10L))
        assertEquals(Action.SUPPRESS, evaluate(PageStats(recent = listOf(true, true, true)), 10L))
    }

    @Test
    fun `update保留累计计数最后误报时间与最后事件时间`() {
        var s = PageStats()
        s = update(s, false, 10L)
        s = update(s, true, 20L)
        s = update(s, false, 30L)
        assertEquals(3, s.total)
        assertEquals(1, s.wrong)
        assertEquals(20L, s.lastWrongAtMs)
        assertEquals(30L, s.lastEventAtMs)
    }

    @Test
    fun `空统计判定为NONE且惩罚为零`() {
        assertEquals(Action.NONE, evaluate(PageStats(), 0L))
        assertEquals(0f, confidencePenalty(PageStats()), 0f)
    }
}
