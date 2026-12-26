package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.ocr.OcrTextNormalizer

/** 微信专用的单笔完成态补充。聊天、列表、余额与自有账户划转不构成新收支。 */
object WechatReceipt {
    private val incoming = listOf("收款到账", "收款成功", "微信支付收款", "已收钱", "已收款", "收到红包", "已存入零钱", "已领取红包", "群收款已到账")
    private val outgoing = listOf("已存入对方零钱", "对方已收款", "已转入对方", "红包已发出", "已发出红包", "已支付群收款")
    private val signed = Regex("""(?m)^[ \t]*([+−－-])[ \t]*[¥￥]?[ \t]*[0-9,]+\.[0-9]{2}[ \t]*元?[ \t]*$""")
    private val internal = listOf("零钱提现", "提现成功", "提现到账", "零钱充值", "零钱通转入", "零钱通转出")
    fun direction(text: String): BillDirection? {
        val normalized = OcrTextNormalizer.normalize(text)
        val compact = normalized.filterNot { it.isWhitespace() }
        if (internal.any { it in compact }) return BillDirection.NEUTRAL
        if (outgoing.any { it in compact }) return BillDirection.EXPENSE
        if (incoming.any { it in compact }) return BillDirection.INCOME
        if (listOf("账单详情", "零钱明细", "交易详情", "转账详情").none { it in compact }) return null
        val amount = signed.findAll(normalized).singleOrNull() ?: return null
        return if (amount.groupValues[1] == "+") BillDirection.INCOME else BillDirection.EXPENSE
    }

    fun matches(text: String) = direction(text)?.let { it != BillDirection.NEUTRAL } == true

    fun classify(pkg: String, cls: String, text: String): PaymentScreenRecognizer.Recognition {
        val raw = PaymentScreenRecognizer.classify(pkg, cls, text)
        if (raw.reason.startsWith("chat") || raw.direction == BillDirection.NEUTRAL) return raw
        if (pkg in ConsAppOrderRecognizer.shopping && BillPagePolicy.shoppingReceipt(text))
            return raw.copy(screen = PaymentScreen.DETAIL, reason = "shoppingReceipt", direction = BillDirection.EXPENSE)
        if (pkg != PaymentScreenRecognizer.WECHAT) return raw
        val direction = direction(text) ?: return raw
        if (raw.screen == PaymentScreen.ENTRY && !matches(text)) return raw
        return raw.copy(
            screen = if (raw.screen == PaymentScreen.SUCCESS) raw.screen else PaymentScreen.DETAIL,
            direction = direction,
            reason = "wechatReceipt",
            scene = if (raw.scene != PaymentScene.UNKNOWN) raw.scene else PaymentScene.WECHAT_BILL_DETAIL
        )
    }
}
