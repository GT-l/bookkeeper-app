package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.ocr.OcrTextNormalizer

/** 微信专用的单笔完成态补充。聊天、列表、余额与自有账户划转不构成新收支。 */
object WechatReceipt {
    private val incoming = listOf("收款到账", "收款成功", "微信支付收款", "已收钱", "已收款", "收到红包", "已存入零钱", "已领取红包", "群收款已到账")
    // v1.7.10：转出详情页状态行是「对方已收钱」，含收入词「已收钱」；
    // 旧词表只收「对方已收款」，转出被下方 incoming 命中记成收入。支出词必须整串包含它。
    private val outgoing = listOf(
        "已存入对方零钱", "对方已收款", "对方已收钱", "已转入对方",
        "红包已发出", "已发出红包", "已支付群收款"
    )
    private val signed = Regex("""(?m)^[ \t]*([+−－-])[ \t]*[¥￥]?[ \t]*[0-9,]+\.[0-9]{2}[ \t]*元?[ \t]*$""")
    private val internal = listOf("零钱提现", "提现成功", "提现到账", "零钱充值", "零钱通转入", "零钱通转出")
    private val feePaid = listOf("扣费成功", "已扣费", "扣款成功", "已扣款", "缴费成功", "已缴费", "支付成功", "已支付", "已付款")
    private val feeContext = listOf("通行费", "高速费", "高速被扫支付", "高速公路", "ETC", "停车费", "自动扣费", "免密扣费")
    private val feeFields = listOf("扣费金额", "扣款金额", "通行费金额", "支付金额", "实付", "实际扣款")
    private val pending = listOf("待缴费", "未缴费", "待扣费", "预计扣费", "扣费失败", "缴费失败", "未扣费", "扣费中", "尚未扣款")
    private val splitSymbol = Regex("""(?m)^([+−－-]?[ \t]*[¥￥]|[+−－-])[ \t]*\n[ \t]*(?=[¥￥]?[0-9])""")
    private val splitDecimal = Regex("""(?m)^([+−－-]?[¥￥]?[0-9]{1,5})[ \t]*\n[ \t]*(\.[0-9]{2}元?)[ \t]*$""")
    private val wrappedId = Regex("""(交易单号[ :：\n\t]*[0-9]{18,30})[ \t]*\n[ \t]*([0-9]{1,10})(?=[ \t]*(?:\n|$))""")
    private val speed = Regex("""(?im)^[ \t]*[0-9]+(?:\.[0-9]+)?[ \t]*\n?[ \t]*[KM]B/S[ \t]*$""")
    private val peerTitle = Regex("""(?m)^[ \t]*([^，,。:：¥￥\r\n]{1,24}?)已收款[ \t]*$""")

    fun peer(text: String): String? {
        if ("转账时间" !in text || "收款时间" !in text || "已存入零钱" in text) return null
        return peerTitle.find(text)?.groupValues?.get(1)?.trim()
            ?.takeUnless { it in setOf("你", "您", "我", "自己", "已", "微信", "微信支付") }
    }

    /** “全部账单”也出现在单笔详情顶部。要求交易状态、时间和单号共同出现。 */
    fun isDetail(text: String): Boolean =
        "当前状态" in text && "支付时间" in text && ("交易单号" in text || "商户单号" in text) &&
            ("支付成功" in text || "付款成功" in text) && signed.findAll(text).singleOrNull() != null

    // 部分 WebView 将商户、金额和状态合成一个 contentDescription。仅拆已完成单笔的字段边界。
    private val inlinePrice = Regex("""[ \t，,]+([+−－-][ \t]*[¥￥]?[0-9,]+\.[0-9]{2})[ \t，,]+(?=当前状态)""")
    private val inlineTransfer = Regex("""[ \t，,]+([¥￥][ \t]*[0-9,]+\.[0-9]{2})[ \t，,]+(?=转账时间|零钱余额)""")
    private val inlineLabel = Regex("""[ \t，,]+(?=支付时间|交易单号|商户单号|收款时间|支付方式|商户全称|收单机构|商品[ \t：:])""")
    private val inlineNav = Regex("""全部账单[ \t，,]+""")

    private fun splitReceipt(text: String): String {
        if ("当前状态" in text && "支付时间" in text && ("交易单号" in text || "商户单号" in text) &&
            ("支付成功" in text || "付款成功" in text) && inlinePrice.containsMatchIn(text)) {
            return inlineLabel.replace(inlineNav.replace(inlinePrice.replace(text, "\n$1\n"), "全部账单\n"), "\n")
        }
        if ("已收款" in text && "转账时间" in text && "收款时间" in text && inlineTransfer.containsMatchIn(text)) {
            return inlineLabel.replace(inlineTransfer.replace(text, "\n$1\n"), "\n")
        }
        return text
    }

    fun prepare(pkg: String, text: String): String {
        if (PaymentScreenRecognizer.normalizePackage(pkg) != PaymentScreenRecognizer.WECHAT) return text
        val joined = splitSymbol.replace(splitReceipt(text), "$1").let { splitSymbol.replace(it, "$1") }
        val amounts = splitDecimal.replace(joined, "$1$2")
        return wrappedId.replace(speed.replace(amounts, ""), "$1$2")
    }

    private val shellLinks = setOf("全部账单", "返回", "关闭", "微信支付", "账单服务", "更多", "账单详情")
    private val receiptLabels = setOf("当前状态", "支付成功", "支付时间", "收单机构", "支付方式", "交易单号", "商户单号")
    private val transferLabels = setOf("转账时间", "收款时间", "零钱余额")

    /** 自绘页可能只暴露导航和字段名。这种空壳只能再取一帧，不能直接入账。 */
    fun needsVisualDetail(pkg: String, text: String): Boolean {
        if (PaymentScreenRecognizer.normalizePackage(pkg) != PaymentScreenRecognizer.WECHAT) return false
        // 已经读到可用金额时一律先走正常节点识别，不能当空壳丢弃文本、强行只走截图 OCR。
        if (com.azu.bookkeeper.automation.dedup.MoneyKey.fenOf(text) != null) return false
        val tokens = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.size !in 1..14) return false
        if ("全部账单" in tokens) return tokens.all { it in shellLinks || it in receiptLabels }
        return "账单详情" in tokens && "转账时间" in tokens && "收款时间" in tokens &&
            tokens.all { it in shellLinks || it in transferLabels }
    }

    fun isPaidFee(text: String): Boolean {
        val compact = text.filterNot(Char::isWhitespace)
        if (pending.any { it in compact } || feeContext.none { it in compact }) return false
        val completed = feePaid.any { it in compact } ||
            listOf("支付时间", "扣费时间", "扣款时间", "缴费时间").any { it in compact }
        val receipt = listOf("账单详情", "交易详情", "扣费凭证", "支付凭证", "缴费详情", "交易单号", "订单号", "商户单号").any { it in compact }
        return completed && (receipt || feeFields.any { it in compact })
    }

    fun isPendingFee(text: String): Boolean {
        val compact = text.filterNot(Char::isWhitespace)
        return pending.any { it in compact }
    }

    fun direction(text: String): BillDirection? {
        val normalized = OcrTextNormalizer.normalize(text)
        val compact = normalized.filterNot { it.isWhitespace() }
        if (internal.any { it in compact }) return BillDirection.NEUTRAL
        // v1.7.10：转账详情页（转账时间 + 收款时间）同时出现带符号金额时，金额符号是方向的
        // 唯一权威——支出页状态行写「对方已收钱」，靠状态词判断会被收入词「已收钱」带偏。
        if ("转账时间" in compact && "收款时间" in compact) {
            signed.find(normalized)?.groupValues?.get(1)?.let { sign ->
                return if (sign == "+") BillDirection.INCOME else BillDirection.EXPENSE
            }
        }
        if (peer(normalized) != null) return BillDirection.EXPENSE
        if ("你已收款" in compact || "您已收款" in compact) return BillDirection.INCOME
        if (isDetail(normalized)) return if (signed.find(normalized)?.groupValues?.get(1) == "+")
            BillDirection.INCOME else BillDirection.EXPENSE
        if (isPaidFee(compact)) return BillDirection.EXPENSE
        if (outgoing.any { it in compact }) return BillDirection.EXPENSE
        if (incoming.any { it in compact }) return BillDirection.INCOME
        if (listOf("账单详情", "零钱明细", "交易详情", "转账详情", "当前状态").none { it in compact }) return null
        // 详情页出现「优惠 -2.00」等第二条负号金额时不能用 singleOrNull 放弃方向；
        // 页首第一条带符号金额就是主交易金额。
        val amount = signed.findAll(normalized).firstOrNull() ?: return null
        return if (amount.groupValues[1] == "+") BillDirection.INCOME else BillDirection.EXPENSE
    }

    fun matches(text: String) = direction(text)?.let { it != BillDirection.NEUTRAL } == true

    fun classify(pkg: String, cls: String, text: String): PaymentScreenRecognizer.Recognition {
        val raw = PaymentScreenRecognizer.classify(pkg, cls, text)
        val normalized = PaymentScreenRecognizer.normalizePackage(pkg)
        if (normalized == PaymentScreenRecognizer.WECHAT && cls.endsWith("LauncherUI") &&
            !WechatNonPaymentPageGuard.shouldSkip(pkg, text)) {
            // 微信小程序 / 部分服务页宿主类名仍是 LauncherUI，不能因类名判成 chatPage 整轮丢弃。
            // 安全边界交给结构性门禁：非主 tab / 会话列表 / 资料页、无「按住说话/发消息」输入结构，
            // 且去掉类名后本身能识别出带完成态/详情凭据的非 ENTRY 页面。
            val standalone = isDetail(text) || isPaidFee(text) ||
                ("转账时间" in text && "收款时间" in text && "已收款" in text) ||
                ("账单详情" in text && ("交易单号" in text || "支付时间" in text)) ||
                run {
                    val bare = PaymentScreenRecognizer.classify(normalized, "", text)
                    bare.screen != PaymentScreen.ENTRY && bare.direction != BillDirection.NEUTRAL &&
                        !bare.reason.startsWith("chat") && BillPagePolicy.hasEvidence(text) &&
                        com.azu.bookkeeper.automation.dedup.MoneyKey.fenOf(text) != null
                }
            if (standalone) return classify(normalized, "", text)
        }
        if (raw.reason.startsWith("chat")) return raw
        // v1.7.9：购物详情页锚点+实付+完成态已自证支出方向，放在 NEUTRAL 早退之前，
        // 防止冻结词表 directionOf 未识别方向把闲鱼/小红书等详情页提前按 NEUTRAL 丢弃。
        if (pkg in ConsAppOrderRecognizer.shopping && BillPagePolicy.shoppingReceipt(text))
            return raw.copy(screen = PaymentScreen.DETAIL, reason = "shoppingReceipt", direction = BillDirection.EXPENSE)
        if (raw.direction == BillDirection.NEUTRAL) return raw
        if (normalized != PaymentScreenRecognizer.WECHAT) return raw
        val direction = direction(text) ?: return raw
        if (raw.screen == PaymentScreen.ENTRY && !matches(text)) return raw
        return raw.copy(
            screen = if (raw.screen == PaymentScreen.SUCCESS) raw.screen else PaymentScreen.DETAIL,
            direction = direction,
            reason = "wechatReceipt",
            scene = when {
                "转账时间" in text && "收款时间" in text && "已收款" in text ->
                    if (direction == BillDirection.INCOME) PaymentScene.WECHAT_TRANSFER_IN else PaymentScene.WECHAT_TRANSFER_OUT
                isDetail(text) -> PaymentScene.WECHAT_BILL_DETAIL
                raw.scene != PaymentScene.UNKNOWN -> raw.scene
                else -> PaymentScene.WECHAT_BILL_DETAIL
            }
        )
    }
}
