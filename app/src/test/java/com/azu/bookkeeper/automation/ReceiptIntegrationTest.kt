package com.azu.bookkeeper.automation

import com.azu.bookkeeper.automation.capture.*
import com.azu.bookkeeper.automation.classify.BusinessTag
import com.azu.bookkeeper.automation.classify.DouyinBusinessTagger
import com.azu.bookkeeper.automation.dedup.MoneyKey
import com.azu.bookkeeper.automation.dedup.ReceiptMatch
import com.azu.bookkeeper.automation.dedup.ReceiptMatch.Decision.*
import com.azu.bookkeeper.automation.ocr.FieldExtractor
import com.azu.bookkeeper.automation.ocr.PaymentTextAnalyzer
import com.azu.bookkeeper.automation.receiver.*
import com.azu.bookkeeper.core.composeRemark
import com.azu.bookkeeper.domain.model.*
import org.junit.Assert.*
import org.junit.Test
import com.azu.bookkeeper.data.local.db.dao.BillDao
import com.azu.bookkeeper.data.local.db.dao.receiptDecision
import com.azu.bookkeeper.data.mapper.toEntity
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking

class ReceiptIntegrationTest {
    private val wx = PaymentScreenRecognizer.WECHAT
    private val ali = PaymentScreenRecognizer.ALIPAY
    private val shop = "com.jingdong.app.mall"
    private val parser = NotificationCaptureParser()
    private val analyzer = PaymentTextAnalyzer()
    private val t = 1700000000000L
    private val order = "订单详情\n已发货\n店铺名称：星河咖啡\n商品名称：生椰拿铁\n商品原价 ¥30.00\n优惠券 ¥8.40\n实付款\n￥21.60\n订单编号 100012345678"
    private fun allowed(pkg: String, text: String) =
        BillPagePolicy.canSubmit(WechatReceipt.classify(pkg, "", text), text, pkg)
    private fun push(text: String, pkg: String = wx) =
        parser.fromText(pkg, text, t, 1, BusinessTag.NONE)

    @Test fun lookupChecksHistoricalReferenceAndRecentSources() = runBlocking {
        val dao = mockk<BillDao>()
        val bill = Bill(bookId = 1, amountFen = 2160, billTime = t, source = BillSource.AUTO_CAPTURE,
            sourcePackage = shop, captureType = CaptureType.ACCESSIBILITY_TEXT, ocrRawText = order)
        val wallet = bill.copy(sourcePackage = wx, billTime = t - 86_400_000L,
            ocrRawText = "微信支付\n商户单号 100012345678")
        val sms = bill.copy(sourcePackage = "sms:建设银行", captureType = CaptureType.SMS,
            remark = "银行扣款-建设银行", ocrRawText = "", billTime = t - 2000L)
        coEvery { dao.receiptCandidates(1L, 2160L, bill.billType.code, t - 90000L, t + 90000L) } returns listOf(sms.toEntity())
        coEvery { dao.byReceiptReference(1L, 2160L, bill.billType.code, "100012345678") } returns
            listOf(wallet.toEntity())
        assertEquals(SAME, dao.receiptDecision(bill))
        // SQL 子串命中还需要解析完整单号，不能把前缀相同的订单吞掉。
        coEvery { dao.byReceiptReference(1L, 2160L, bill.billType.code, "100012345678") } returns
            listOf(wallet.copy(ocrRawText = wallet.ocrRawText + "9").toEntity())
        assertEquals(REVIEW, dao.receiptDecision(bill))
        assertEquals(NEW, dao.receiptDecision(bill, smsWindow = 1000L))
    }

    @Test fun shoppingPackagesAndNotes() {
        for (pkg in ConsAppOrderRecognizer.shopping) {
            assertTrue(pkg, PaymentScreenRecognizer.isPaymentPackage(pkg))
            assertTrue(pkg, allowed(pkg, order))
            assertFalse(pkg, allowed(pkg, order.replace("已发货", "待付款")))
            assertFalse(pkg, allowed(pkg, order.replace("已发货", "已退款")))
        }
        val a = analyzer.analyze(order)
        assertEquals("星河咖啡 · 生椰拿铁", composeRemark(a.merchant, a.goods))
        assertEquals(2160L, a.amountFen)
        assertEquals(a.amountFen, MoneyKey.fenOf(order))
        assertEquals(a.amountFen, FieldExtractor().extract(order).amountFen)
    }

    @Test fun disambiguateDiscountAndOrderQuantity() {
        listOf("实付 共2件 ¥21.60", "实付款金额 ￥21.60", "实际支付：21.60元", "付款金额 21.60元",
            "实付价：¥21.60", "优惠后支付 21.60元").forEach { line ->
            val text = "支付成功\n商品原价 ¥39.90\n优惠 ¥18.30\n$line"
            assertEquals(line, 2160L, analyzer.analyze(text).amountFen)
            assertEquals(line, 2160L, MoneyKey.fenOf(text))
        }
        for (text in listOf("原价 ¥39.90", "订单原价\n¥39.90", "价格明细\n商品原价 ¥120\n实付 ¥0.00",
            "优惠 ¥18.00\n余额 ¥200.00", "实付 ¥19.90\n实付款 ¥29.90")) {
            assertNull(text, analyzer.analyze(text).amountFen)
            assertNull(text, FieldExtractor().extract(text).amountFen)
            assertNull(text, MoneyKey.fenOf(text))
        }
    }

    @Test fun wechatDirectionsAndExclusions() {
        listOf("微信支付收款\n¥9.90", "收到红包\n¥6.66", "零钱明细\n+8.00\n交易对方 张三",
            "转账详情\n已存入零钱\n¥18.00", "群收款已到账\n¥8.00").forEach { text ->
            assertTrue(text, BillPagePolicy.hasEvidence(text))
            assertFalse(text, WechatNonPaymentPageGuard.shouldSkip(wx, text))
            assertTrue(text, allowed(wx, text))
            assertEquals(text, BillDirection.INCOME, WechatReceipt.classify(wx, "", text).direction)
        }
        listOf("已存入对方零钱\n¥50.00", "零钱明细\n-8.00\n交易对方 李四", "红包已发出\n¥8.80").forEach { text ->
            assertTrue(text, BillPagePolicy.hasEvidence(text))
            assertFalse(text, WechatNonPaymentPageGuard.shouldSkip(wx, text))
            assertTrue(text, allowed(wx, text))
            assertEquals(text, BillDirection.EXPENSE, WechatReceipt.classify(wx, "", text).direction)
        }
        listOf("按住说话\n支付成功\n¥88", "零钱余额 ¥100.00", "收款码\n¥19.00",
            "已退款\n¥8.00", "提现到账\n¥50", "支付失败\n¥90").forEach { assertFalse(it, allowed(wx, it)) }
    }

    @Test fun shoppingNotificationsNeedAnOrderAndWalletTotalsAreNotReceipts() {
        assertNull(push("社区私信\n支付成功 ¥500.00", shop))
        assertNotNull(push(order, shop))
        assertNull(push("微信支付\n今日累计收款到账 81.50元"))
        val text = "微信支付\n收款到账 21.60元\n今日累计收款到账 81.50元"
        assertNotNull(push(text))
        assertEquals(2160L, analyzer.analyze(text).amountFen)
    }

    @Test fun walletVoiceNotifications() {
        val wxEvent = push("微信支付\n微信支付收款 18.00元")!!
        val aliEvent = push("支付宝\n支付宝到账18.00元", ali)!!
        for (event in listOf(wxEvent, aliEvent)) {
            assertEquals(BillDirection.INCOME.name, event.direction)
            assertTrue(event.pendingMerchant.isNotBlank())
            assertFalse(PaymentEntryGuard.isEntryLike(event.rawText))
            assertEquals(1800L, FieldExtractor().extract(event.rawText).amountFen)
        }
    }

    @Test fun smsNetAndDeclined() {
        val sms = SmsCaptureParser(BankSmsWhitelist(), SmsRuleSet(), BankAccountMapper(), DouyinBusinessTagger())
        val text = "尾号1234消费，订单金额30.00元，优惠8.40元，实际扣款21.60元，余额819.90元"
        assertEquals(2160L, sms.parse("95533", text, t, emptyList())!!.amountFen)
        assertNull(sms.parse("95533", "您尾号1234消费失败21.60元", t, emptyList()))
    }

    @Test fun notificationsAndUpdates() {
        val incoming = push("微信支付\n微信支付收款 18.00元")!!
        assertEquals(BillDirection.INCOME.name, incoming.direction)
        assertEquals(wx, incoming.packageName)
        assertEquals(1800L, analyzer.analyze(incoming.rawText).amountFen)
        assertNotEquals(incoming.eventId, push("微信支付\n微信支付收款 28.00元")!!.eventId)
        val expense = push("支付宝\n你已向星河咖啡付款21.60元", ali)!!
        assertEquals(BillDirection.EXPENSE.name, expense.direction)
        val fields = analyzer.analyze(expense.rawText)
        assertEquals("星河咖啡", fields.merchant)
        assertEquals(2160L, fields.amountFen)
        assertNull(push("张三\n支付成功 ¥90.00"))
        assertNull(push("微信支付\n即将扣款 ¥50.00"))
        assertNull(push("微信支付\n支付成功后领取优惠券 ¥8.00"))
        assertNull(push("微信支付\n支付成功 ¥50.00", "untrusted"))
        assertNull(push("微信支付\n支付成功"))
        NotificationEvidence.received(wx, t)
        assertFalse(NotificationEvidence.consume(ali, t))
        assertTrue(NotificationEvidence.consume(wx, t))
        assertFalse(NotificationEvidence.consume(wx, t))
    }

    @Test fun smsMapsLastFourAndFiltersFailures() {
        val sms = SmsCaptureParser(BankSmsWhitelist(), SmsRuleSet(), BankAccountMapper(), DouyinBusinessTagger())
        val cards = listOf(Account(1, 1, "建设银行 1234"), Account(2, 1, "建设银行 5678"))
        val body = "您尾号5678的卡消费人民币21.60元，商户名称：星河咖啡，余额819.90元"
        val result = sms.parse("+8695533", body, t, cards)!!
        assertEquals(2160L, result.amountFen)
        assertEquals(2L, result.accountId)
        assertEquals("星河咖啡", result.merchant)
        for (suffix in listOf("扣款失败", "交易失败", "验证码", "预授权", "退款")) {
            assertNull(suffix, sms.parse("95533", body + suffix, t, cards))
        }
        assertNull(sms.parse("13800000000", body, t, cards))
    }

    @Test fun crossSourceEvidenceAndIndependentOrders() {
        val a = Bill(bookId = 1, amountFen = 2160, billTime = t, source = BillSource.AUTO_CAPTURE,
            sourcePackage = shop, captureType = CaptureType.ACCESSIBILITY_TEXT, remark = "星河咖啡 · 生椰拿铁", ocrRawText = order)
        val b = a.copy(sourcePackage = wx, billTime = t + 86400000, ocrRawText = "微信支付\n商户单号 100012345678")
        assertEquals(SAME, ReceiptMatch.decide(a, b))
        assertEquals(NEW, ReceiptMatch.decide(a, b.copy(bookId = 2)))
        assertEquals(NEW, ReceiptMatch.decide(a, b.copy(billType = BillType.INCOME)))
        assertEquals(NEW, ReceiptMatch.decide(a, a.copy(ocrRawText = order.replace("12345678","99999999"))))
        val n = a.copy(captureType = CaptureType.NOTIFICATION, sourcePackage = wx,
            ocrRawText = "微信支付\n支付成功", billTime = t + 2000L, remark = "星河咖啡")
        assertEquals(SAME, ReceiptMatch.decide(a, n))
        val sms = n.copy(captureType = CaptureType.SMS, sourcePackage = "", ocrRawText = "",
            billTime = t + 30000L, remark = "银行扣款-建设银行")
        assertEquals(REVIEW, ReceiptMatch.decide(a, sms))
        assertEquals(NEW, ReceiptMatch.decide(a, sms.copy(billTime = t + 3600000L)))
    }
}
