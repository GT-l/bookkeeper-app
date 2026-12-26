package com.azu.bookkeeper.automation

import com.azu.bookkeeper.automation.capture.*
import com.azu.bookkeeper.automation.dedup.*
import com.azu.bookkeeper.automation.feedback.FeedbackAdaptionPolicy as Feedback
import com.azu.bookkeeper.automation.feedback.PageFingerprint
import com.azu.bookkeeper.automation.learning.*
import com.azu.bookkeeper.automation.ocr.PaymentTextAnalyzer
import com.azu.bookkeeper.ui.quick.CaptureOutcome
import org.junit.Assert.*
import org.junit.Test

/** 合成输入，无真实账单。仅调用 JVM 可执行的识别逻辑，不写库。 */
class RecognitionRegressionTest {
    private val pkg = PaymentScreenRecognizer.WECHAT
    private val analyzer = PaymentTextAnalyzer()

    private fun receipt(text: String): Boolean {
        val a = analyzer.analyze(text)
        val earlyReject = BillPagePolicy.reject(text) || WechatNonPaymentPageGuard.shouldSkip(pkg, text)
        val receipt = CaptureOutcome(
            a.amountFen, a.merchant, rawText = text, packageName = pkg, confidence = a.confidence
        ).hasReceiptEvidence
        return !earlyReject && receipt
    }

    @Test fun ordinaryReceipt() {
        val text = "支付成功\n星河咖啡\n实付 ¥21.60\n原价 ¥30.00"
        assertTrue(receipt(text))
        assertEquals(2160L, analyzer.analyze(text).amountFen)
    }

    @Test fun balanceIsNotTheCharge() {
        val text = "账单详情\n咖啡店\n-21.60\n支付成功\n账户余额 ¥819.90\n交易时间 2026-12-24 10:10:02"
        assertTrue(receipt(text))
        assertEquals(2160L, analyzer.analyze(text).amountFen)
    }

    @Test fun dedupMustUseChargeInsteadOfBalance() {
        val text = "账单详情\n咖啡店\n-21.60\n支付成功\n账户余额 ¥819.90\n交易时间 2026-12-24 10:10:02"
        val refined = ScreenTextCollector.refine(pkg, text)
        assertEquals(analyzer.analyze(refined).amountFen, MoneyKey.fenOf(refined))
    }

    @Test fun originalPriceIsNotTheCharge() {
        val text = "账单详情\n-21.60\n星河咖啡\n商品原价 ¥30.00\n交易时间 2026-12-24 10:10:02"
        receipt(text)
        assertEquals(2160L, analyzer.analyze(text).amountFen)
    }

    @Test fun promoIsNotAReceipt() =
        assertFalse(receipt("会员中心\n支付成功后领取优惠券\n立减 ¥5.00\n星河咖啡"))

    @Test fun helpIsNotAReceipt() =
        assertFalse(receipt("常见问题\n为什么显示支付成功却没收到货\n商品价格 ¥99.00"))

    @Test fun checkoutIsNotAReceipt() =
        assertFalse(receipt("提交订单\n星河咖啡\n实付 ¥18.00\n返回购物车"))

    @Test fun sameAmountDoesNotMeanSingleItem() =
        assertFalse(receipt("星河咖啡\n交易成功\n实付 ¥18.00\n星河面包\n交易成功\n实付 ¥18.00"))

    @Test fun separateReminderDoesNotEraseReceipt() {
        val text = "支付成功\n实付 ¥18.00\n星河咖啡\n您还有一笔待付款订单"
        receipt(text)
        // 允许转人工，不能在提取主交易之前整页丢弃。
        assertFalse(BillPagePolicy.reject(text))
    }

    @Test fun templateAndTransactionAreDifferent() {
        val text = "支付成功\n星河咖啡\n¥18.00"
        val changed = text.replace("18.00", "28.00")
        assertEquals(PageFingerprint.of(pkg, text), PageFingerprint.of(pkg, changed))
        assertNotEquals(analyzer.analyze(text).amountFen, analyzer.analyze(changed).amountFen)
    }

    @Test fun firstAndSecondParentLookupAgree() {
        AdjacentPageTracker.clear()
        try {
            val text = "支付成功\n星河咖啡\n¥18.00"
            val old = "订单列表"
            AdjacentPageTracker.observe(pkg, old, 1000L)
            val first = AdjacentPageTracker.parentHash(pkg, text, 2000L)
            val second = AdjacentPageTracker.parentHash(pkg, text, 2100L)
            assertEquals(PageFingerprint.of(pkg, old), second)
            assertEquals(second, first)
        } finally {
            AdjacentPageTracker.clear()
        }
    }

    @Test fun manualLearningUsesOneSevenDayWindow() {
        var stats: ManualPageLearningPolicy.Snapshot? = null
        for (day in listOf(0, 6, 12)) {
            stats = ManualPageLearningPolicy.onManualCapture(stats, 1000L + day * 86400000L)
        }
        assertFalse(stats!!.learned)
    }

    @Test fun cashierMustResetOldSessionEvenIfItIsIneligible() {
        val text = "确认付款\n付款方式 零钱\n支付金额 ¥18.00"
        assertTrue(BillPagePolicy.reject(text))
        assertTrue(BillPagePolicy.isCashier(pkg, text))
        assertFalse(BillPagePolicy.isCashier(pkg, "按住说话\n确认付款\n¥18.00"))
    }

    @Test fun annotationNeverReusesPastAmount() {
        val old = "星河咖啡\n¥18.00"
        assertEquals(2800L, TextAnnotationPolicy.currentAmount(old, "¥18.00", "星河咖啡\n¥28.00"))
        assertNull(TextAnnotationPolicy.currentAmount(old, "¥18.00", "星河咖啡\n订单号 942365822"))
        assertNull(TextAnnotationPolicy.currentAmount(old, "¥18.00", "原价\n¥28.00"))
        assertNull(TextAnnotationPolicy.currentAmount(old, "¥18.00", "账户余额\n¥28.00"))
    }
}
