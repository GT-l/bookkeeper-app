package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.dedup.MoneyKey
import com.azu.bookkeeper.automation.ocr.OcrTextNormalizer
import com.azu.bookkeeper.automation.ocr.UiChromeText
import com.azu.bookkeeper.automation.ocr.PaidAmount

/** 自动识屏、重读和 OCR 共用的否定条件。订单号、结果页类名都不能覆盖失败或待付款状态。 */
object BillPagePolicy {
    private val blocked = listOf(
        "支付失败", "付款失败", "扣款失败", "转账失败", "交易失败", "支付未成功", "支付不成功",
        "未支付", "未付款", "支付超时", "订单已取消", "订单已关闭", "订单关闭", "交易关闭", "已取消", "支付成功后可", "付款成功后可", "支付成功即可",
        "已取消支付", "支付已取消", "支付取消", "取消付款", "等待付款", "等待支付",
        "待付款", "待支付", "去付款", "去支付", "继续支付", "立即付款", "立即支付",
        "确认支付", "确认付款", "输入支付密码", "请输入密码", "支付处理中", "按住说话", "输入消息", "表情按钮", "等待对方确认收款"
    )
    private val listTitles = setOf("全部账单", "我的订单", "全部订单", "账单列表", "交易记录", "收支明细")
    private val detail = listOf("账单详情", "交易详情", "转账详情", "订单详情", "支付凭证")
    private val paidFields = listOf("实付", "支付时间", "付款时间", "交易时间", "交易单号", "转账单号", "商户单号")

    fun reject(text: String): Boolean {
        if (text.isBlank()) return false // 仍可走已授权的截图通道
        val normalized = OcrTextNormalizer.normalize(text)
        val compact = normalized.filterNot { it.isWhitespace() }
        if (blocked.any { it in compact } || PaymentSceneSilencer.shouldSilence(text)) return true
        if (ForegroundShadeGuard.hasShadeMarkers(normalized)) return true
        if (UiChromeText.isBillListPage(normalized) || PaidAmount.unsafe(normalized)) return true
        if (normalized.lineSequence().any { it.trim() in listTitles } &&
            normalized.lineSequence().count { MoneyKey.fenOf(it) != null } > 1 &&
            detail.none { it in compact }) return true
        return false
    }

    fun hasEvidence(text: String): Boolean {
        if (PaymentEvidence.hasEvidence(text)) return true
        val compact = text.filterNot { it.isWhitespace() }
        return PaymentEvidence.hasEvidence(compact) ||
            PaymentEvidence.KIND_SUCCESS_WORD in PaymentEvidence.evidenceKinds(compact) ||
            "成功付款" in compact || "订单详情" in compact
    }

    /** 商品说明、收款方或订单号单独配一个价格并不证明付款。 */
    fun canSubmit(recognition: PaymentScreenRecognizer.Recognition, text: String): Boolean {
        if (text.isBlank() || recognition.screen == PaymentScreen.ENTRY || reject(text)) return false
        if (recognition.reason.startsWith("chat") || RefundPageGuard.isRefundPage(text)) return false
        if (recognition.screen == PaymentScreen.SUCCESS && !recognition.reason.startsWith("className:") &&
            recognition.reason != "keyword:微信支付" && recognition.reason != "keyword:已完成"
        ) {
            return true
        }
        val compact = text.filterNot { it.isWhitespace() }
        if ("成功付款" in compact || "已到账" in compact ||
            PaymentEvidence.KIND_SUCCESS_WORD in PaymentEvidence.evidenceKinds(compact.replace("已完成", ""))) return true
        if (paidFields.any { it in compact }) return true
        return detail.any { it in compact } && listOf("当前状态", "付款方式", "支付方式", "商户全称", "交易对方")
            .any { it in compact }
    }

    fun needsAmount(text: String): Boolean =
        MoneyKey.fenOf(text) == null && PaymentEvidence.KIND_AMOUNT !in PaymentEvidence.evidenceKinds(
            text.filterNot { it.isWhitespace() }
        )

    fun matchesWindow(expectedPackage: String, expectedId: Int, actualPackage: String, actualId: Int): Boolean =
        expectedPackage.isNotBlank() &&
            PaymentScreenRecognizer.normalizePackage(expectedPackage) == PaymentScreenRecognizer.normalizePackage(actualPackage) &&
            (expectedId < 0 || actualId == expectedId)
}
