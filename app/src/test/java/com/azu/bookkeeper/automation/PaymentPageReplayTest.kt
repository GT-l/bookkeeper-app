package com.azu.bookkeeper.automation

import com.azu.bookkeeper.automation.capture.*
import com.azu.bookkeeper.automation.dedup.*
import com.azu.bookkeeper.automation.ocr.FieldExtractor
import com.azu.bookkeeper.automation.ocr.PaymentTextAnalyzer
import com.azu.bookkeeper.domain.model.*
import com.azu.bookkeeper.ui.quick.CaptureOutcome
import com.azu.bookkeeper.ui.quick.awaitCapture
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** 合成页面，覆盖可见文本、自动提交和快捷识屏几个不同入口。 */
class PaymentPageReplayTest {
    private val wx = PaymentScreenRecognizer.WECHAT
    private val ali = PaymentScreenRecognizer.ALIPAY
    private val time = 1_800_000_000_000L
    private val detail = "账单详情\n京沪高速\n-26.80\n交易成功\n付款时间 2026-08-06 11:12:13"
    private val order = "$detail\n支付宝交易号\n2026080611001234567890"
    private fun bill(raw: String) = Bill(bookId = 1, amountFen = 2680, billTime = time,
        remark = "京沪高速", source = BillSource.AUTO_CAPTURE, sourcePackage = ali,
        captureType = CaptureType.ACCESSIBILITY_TEXT, ocrRawText = raw)

    @Test fun alipayHomeBlocksPreviewBeforeAnySubmission() {
        val preview = "付款成功\n京沪高速\n¥26.80"
        for (home in listOf("扫一扫\n收付款\n出行\n卡包", "首页\n理财\n消息3\n我的",
            "消息简报\n查看全部消息", "最新消息\n扫一扫", "首页 理财 消息 我的")) {
            val text = "$home\n$preview"
            assertTrue(home, BillPagePolicy.rejectScreen(ali, text))
            assertFalse(home, CaptureOutcome(2680, "京沪高速", rawText = text, packageName = ali).hasReceiptEvidence)
        }
        assertFalse(BillPagePolicy.rejectScreen(ali, order + "\n返回首页"))
        assertTrue(CaptureOutcome(2680, "京沪高速", rawText = order, packageName = ali).hasReceiptReference)
        assertFalse(AlipayHomeGuard.matches(wx, "首页\n消息\n我的"))
    }

    @Test fun rejectAndPromptGateIgnoreChangingChromeButNotNewOrders() {
        val guard = ScreenRepeatGuard()
        val changed = "11:12\n$order\n查看电子凭证"
        val next = order.replace("1234567890", "9876543210")
        assertTrue(guard.claimPrompt(1, ali, order, time))
        assertFalse(guard.claimPrompt(1, ali, changed, time + 20_000))
        assertTrue(guard.claimPrompt(2, ali, order, time + 21_000))
        guard.rejected(ali, order, time)
        assertTrue(guard.skip(ali, changed, time + 100_000))
        assertFalse(guard.skip(ali, next, time + 100_000))
        assertFalse(guard.skip(ali, order, time + 601_000))
    }

    @Test fun longAlipayOrderKeepsIdThroughCaptureAndConfirmation() {
        val long = detail + "\n其他信息".repeat(500) + "\n支付宝交易号：复制\n2026080611001234567890"
        val bounded = ReceiptMatch.boundedText(long)
        assertTrue(bounded.length <= 2000)
        assertEquals(listOf("2026080611001234567890"), ReceiptMatch.ids(bounded))
        val saved = bill(bounded).copy(verifyStatus = VerifyStatus.USER_CORRECTED)
        assertEquals(ReceiptMatch.Decision.SAME, ReceiptMatch.decide(saved, bill(order).copy(billTime = time + 86400000)))
        assertEquals(ReceiptMatch.Decision.NEW, ReceiptMatch.decide(saved, bill(order.replace("1234567890", "9876543210"))))
    }

    @Test fun partialAlipayPageIsNotASecondHistoricalPayment() {
        val sparse = bill("账单详情\n京沪高速\n-26.80\n交易成功").copy(createAt = time)
        val loaded = bill(order).copy(billTime = time - 86400000, createAt = time + 3000)
        assertEquals(ReceiptMatch.Decision.SAME, ReceiptMatch.decide(sparse, loaded))
        assertEquals(ReceiptMatch.Decision.SAME, ReceiptMatch.decide(loaded, sparse))
        assertEquals(ReceiptMatch.Decision.NEW, ReceiptMatch.decide(sparse, loaded.copy(createAt = time + 600000)))
    }

    @Test fun wechatNavigationOnlyCanTryOcrButCannotBeBooked() {
        val shell = "关闭\n全部账单"
        assertTrue(WechatReceipt.needsVisualDetail(wx, shell))
        assertTrue(BillPagePolicy.rejectScreen(wx, shell))
        for (extra in listOf("交易记录\n¥15.00", "请输入支付密码", "按住说话", "付款码")) {
            assertFalse(WechatReceipt.needsVisualDetail(wx, "$shell\n$extra"))
        }
    }

    @Test fun progressiveDetailsAndDistinctPayments() {
        assertEquals(ReceiptMatch.Decision.SAME, ReceiptMatch.decide(bill(detail), bill(order)))
        assertEquals(ReceiptMatch.Decision.NEW, ReceiptMatch.decide(bill(detail), bill(detail.replace("12:13","12:33"))))
        val sparse = bill("账单详情\n交易成功\n-26.80").copy(remark = "", billTime = time + 25_000)
        assertEquals(ReceiptMatch.Decision.REVIEW, ReceiptMatch.decide(bill(order), sparse))
    }

    private fun checkWechat(text: String, cls: String = "") {
        val prepared = WechatReceipt.prepare(wx, text)
        assertFalse("blocked $text", BillPagePolicy.rejectScreen(wx, prepared))
        assertTrue("idle $text", BillPagePolicy.hasEvidence(prepared))
        val recognition = WechatReceipt.classify(wx, cls, prepared)
        val refined = ScreenTextCollector.refine(wx, prepared)
        assertFalse("entry $text", PaymentEntryGuard.isEntryLike(refined))
        assertFalse("amount $text", BillPagePolicy.needsAmount(refined))
        assertTrue("auto $recognition", BillPagePolicy.canSubmit(recognition, refined, wx))
        assertEquals(BillDirection.EXPENSE, recognition.direction)
        assertEquals(2680L, PaymentTextAnalyzer().analyze(refined).amountFen)
        assertEquals(2680L, FieldExtractor().extract(refined).amountFen)
        assertTrue("manual $text", CaptureOutcome(2680, "京沪高速", rawText = refined, packageName = wx).hasReceiptEvidence)
    }

    @Test fun tollViaAutomaticAndManualEntrypoints() {
        checkWechat("微信支付\n高速公路通行费\n自动扣费凭证\n扣费成功\n扣费金额\n￥\n26\n.80\n支付方式\n零钱")
        checkWechat("微信支付\nETC通行费\n扣费金额 26.80元\n扣费时间 2026-08-06 11:12:13\n付款方式\n银行卡")
        checkWechat("账单详情\n京沪高速\n-\n26.80\n当前状态\n支付成功\n商品说明\n高速费\n支付时间 2026-08-06 11:12:13\n交易单号 2026080611001234567890",
            "com.tencent.mm.ui.LauncherUI")
        checkWechat("微信支付\n支付成功\n星河咖啡\n￥26.80")
    }

    @Test fun feeAndChatNegatives() {
        for (status in listOf("扣费失败", "未缴费", "待扣费", "预计扣费", "已退款", "扣费中", "按住说话")) {
            val text = "微信支付\n高速通行费\n账单详情\n$status\n扣费金额 ¥26.80"
            assertFalse(status, BillPagePolicy.canSubmit(WechatReceipt.classify(wx, "", text), text, wx))
        }
        val text = "微信支付\n高速通行费\n扣费成功\n扣费金额 ¥26.80"
        assertFalse(BillPagePolicy.canSubmit(WechatReceipt.classify(wx, "ChattingUI", text), text, wx))
    }

    // 只保留截图版式，用合成的账号、日期、交易号和对方昵称。
    private val walletId = "4200000000000000000000000001"
    private fun sampleDetail(title: String, price: String, item: String, payment: String, footer: String) =
        "16:20\n0.19\nKB/S\n5G\n全部账单\n$title\n−$price\n当前状态\n支付成功\n" +
            "支付时间\n2026年08月06日 11:12:13\n$item\n收单机构\n财付通支付科技有限公司\n" +
            "支付方式\n$payment\n交易单号\n" + walletId.dropLast(2) + "\n01\n商户单号\n$footer\n账单服务"

    private fun replay(raw: String, fen: Long, dir: BillDirection, cls: String = ""): String {
        val prepared = WechatReceipt.prepare(wx, ScreenTextCollector.normalize(raw))
        val text = ScreenTextCollector.refine(wx, prepared)
        assertFalse("屏幕被拦截", BillPagePolicy.rejectScreen(wx, prepared))
        assertFalse("单笔被判列表", com.azu.bookkeeper.automation.ocr.UiChromeText.isBillListPage(text))
        assertTrue("未触发", BillPagePolicy.hasEvidence(prepared))
        val recognition = WechatReceipt.classify(wx, cls, prepared)
        assertEquals("收支方向", dir, recognition.direction)
        assertFalse("误认为退款", RefundPageGuard.shouldSkipAutoRecord(text))
        assertFalse("误认为收银台", PaymentEntryGuard.isEntryLike(text))
        assertTrue("自动识别 $recognition", BillPagePolicy.canSubmit(recognition, text, wx))
        assertTrue("手动识别", CaptureOutcome(fen, "", rawText = text, packageName = wx).hasReceiptEvidence)
        assertEquals(fen, PaymentTextAnalyzer().analyze(text).amountFen)
        assertEquals(fen, FieldExtractor().extract(text).amountFen)
        assertEquals(fen, MoneyKey.fenOf(text))
        return text
    }

    @Test fun virtualWechatNodesRejoinOnlyTheCurrentReceipt() {
        val shell = "全部账单\n当前状态\n支付时间\n交易单号"
        assertTrue(WechatReceipt.needsVisualDetail(wx, shell))
        assertFalse(WechatReceipt.needsVisualDetail(wx, "$shell\n按住说话"))
        assertFalse(WechatReceipt.needsVisualDetail(ali, shell))
        for ((title, price, fen) in listOf(Triple("微信小店", "7.80", 780L), Triple("高速通行费", "2.00", 200L))) {
            val raw = sampleDetail(title, price, "", "零钱", "123456789012")
            val full = WechatReceipt.prepare(wx, raw)
            val recovered = ForegroundTarget.recoverWechat("$shell\n−$price", full)
            replay(recovered, fen, BillDirection.EXPENSE, "com.tencent.mm.ui.LauncherUI")
            val conflict = "$shell\n−99.00"
            assertEquals(conflict, ForegroundTarget.recoverWechat(conflict, full))
        }
        val transferShell = "转账时间\n收款时间\n账单详情"
        assertTrue(WechatReceipt.needsVisualDetail(wx, transferShell))
        for ((status, direction) in listOf("小明已收款" to BillDirection.EXPENSE,
            "你已收款，资金已存入零钱" to BillDirection.INCOME)) {
            val full = WechatReceipt.prepare(wx, transfer(status))
            replay(ForegroundTarget.recoverWechat(transferShell, full), 10000, direction)
        }
    }

    @Test fun webViewSingleDescriptionStillHasReceiptStructure() {
        val raw = "全部账单 微信小店 −7.80 当前状态 支付成功 支付时间 2026年08月06日 11:12:13 交易单号 $walletId"
        replay(raw, 780, BillDirection.EXPENSE)
        replay("小明已收款 ¥100.00 转账时间 2026年08月06日 11:12:13 收款时间 2026年08月06日 11:12:28",
            10000, BillDirection.EXPENSE)
        assertEquals(raw, WechatReceipt.prepare(ali, raw))
        val chat = "小明已收款 ¥100.00 按住说话"
        assertEquals(chat, WechatReceipt.prepare(wx, chat))
    }

    @Test fun wechatShopDetailHasAllBillsLink() {
        val sample = sampleDetail("微信小店", "7.80", "", "某银行储蓄卡(1234)", "2026080611112222\n商家订单详情\n1款商品") +
            "\n对订单有疑惑\n发起群收款\n在此商户的交易\n申请电子凭证"
        val text = replay(sample, 780L, BillDirection.EXPENSE)
        assertEquals("微信小店", PaymentTextAnalyzer().analyze(text).merchant)
        assertTrue(walletId in ReceiptMatch.ids(text))
    }

    @Test fun highwayDetailWithBarcodeAndRefundHint() {
        val sample = sampleDetail("速通卡\n北京速通科技有限公司", "2.00", "商品\n高速被扫支付-京A00000\n商户全称\n北京速通科技有限公司",
            "零钱", "可在支持的商户扫码退款\n850000000000000000000000")
        val text = replay(sample, 200L, BillDirection.EXPENSE, "com.tencent.mm.ui.LauncherUI")
        val analysis = PaymentTextAnalyzer().analyze(text)
        assertEquals("北京速通科技有限公司", analysis.merchant)
        assertEquals("高速通行费", analysis.goods)
        assertEquals(listOf(walletId), ReceiptMatch.ids(text))
        assertTrue(RefundPageGuard.isRefundPage(text + "\n退款成功"))
    }

    private fun transfer(status: String) = "16:19\n27.0\nKB/S\n$status\n¥100.00\n转账时间\n2026年08月06日 11:12:13\n收款时间\n2026年08月06日 11:12:28\n账单详情"

    @Test fun peerReceivedTransferIsExpense() {
        val text = replay(transfer("小明已收款"), 10000, BillDirection.EXPENSE)
        assertEquals("小明", PaymentTextAnalyzer().analyze(text).merchant)
        assertEquals(PaymentScene.WECHAT_TRANSFER_OUT, WechatReceipt.classify(wx, "", text).scene)
    }

    @Test fun selfReceivedTransferIsIncome() {
        val text = replay(transfer("你已收款，资金已存入零钱").replace("转账时间", "零钱余额\n转账时间"),
            10000, BillDirection.INCOME)
        assertEquals("微信收款", PaymentTextAnalyzer().analyze(text).merchant)
        assertEquals(PaymentScene.WECHAT_TRANSFER_IN, WechatReceipt.classify(wx, "", text).scene)
    }

    @Test fun channelCancellationDoesNotSwallowManualResult() = runBlocking {
        val result = awaitCapture<String>(1000) { throw CancellationException("通道超时") }
        assertNull(result)
        assertTrue(isActive)
    }

    @Test fun timeoutRejectsLateResultAndNextRequestCanFinish() = runBlocking {
        val late = CompletableDeferred<String>()
        val first = awaitCapture(40L) { withContext(NonCancellable) { late.await() } }
        assertNull(first)
        late.complete("过期结果")
        assertEquals("已结束", awaitCapture(1000L) { "已结束" })
    }
}
