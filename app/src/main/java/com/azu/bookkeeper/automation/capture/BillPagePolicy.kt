package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.dedup.MoneyKey
import com.azu.bookkeeper.automation.ocr.OcrTextNormalizer
import com.azu.bookkeeper.automation.ocr.UiChromeText
import com.azu.bookkeeper.automation.ocr.PaidAmount
import com.azu.bookkeeper.core.SafeRegex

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

    private val promo = Regex("""(?:支付|付款|交易)成功(?:后|即可|可获|可领|将获|再领)|为什么显示支付成功|支付成功却|未实际支付|支付成功示例|支付成功截图""")
    /** 硬收银台词：命中即拦。 */
    private val checkout = listOf("提交订单", "确认订单", "返回购物车", "待提交", "去结算", "下单支付", "预估实付", "待扣款", "预授权", "扣款失败", "付款处理中", "交易未完成")
    private val complete = listOf("交易成功", "支付成功", "付款成功", "已支付", "已付款", "交易完成",
        "已发货", "已签收", "待发货", "待收货", "已送达", "已完成", "交易已完成", "待评价", "已取货")
    private val unrelated = Regex("""^(?:您|你)?还有(?:一|[0-9]+)笔待(?:付款|支付)订单[。！!]?$""")
    private val paidLine = Regex("""实付(?:款|金额)?[ :：]*[¥￥]?[0-9]""")
    private val order = Regex("""(?:订单编号|订单号|交易单号|商户单号)[ :：\n]*[a-zA-Z0-9_-]{6,}""")
    /** 15~24 位连续数字串（订单号量级），绝不会是金额/手机号/日期（如小红书 P801216... 或纯数字单号）。 */
    private val longSerialToken = SafeRegex.of("""(?:^|[^0-9])[0-9]{12,24}(?:[^0-9]|$)""")

    /** 剔除独立成行的「复制」按钮，避免它把「订单号」标签与下一行单号隔开。 */
    private fun stripCopyButtons(text: String): String =
        text.lines().filterNot { it.trim() == "复制" }.joinToString("\n")

    private fun hasOrderAnchor(text: String, compact: String): Boolean {
        val clean = stripCopyButtons(text)
        val joined = OrderIdLineJoiner.join(clean)
        if (order.containsMatchIn(joined) || "订单详情" in compact || "交易详情" in compact) return true
        // 小红书/闲鱼等详情页：OCR 可能漏读或误读「订单号」标签（如「订单缩号」），
        // 只要页面含「订单」字段区字样 + 12~24 位独立长单号 token 即视为有单号锚点。
        if ("订单" in compact && longSerialToken.containsMatchIn(text)) return true
        return false
    }

    fun shoppingReceipt(text: String): Boolean {
        val compact = text.filterNot { it.isWhitespace() }
        if (reject(text) || RefundPageGuard.shouldSkipAutoRecord(text)) return false
        val settled = complete.any { it in compact } || "支付时间" in compact || "付款时间" in compact
        val anchored = hasOrderAnchor(text, compact)
        return settled && anchored && PaidAmount.resolved(text) != null
    }

    fun rejectScreen(pkg: String, text: String): Boolean = rejectScreenReason(pkg, text).isNotEmpty()

    /** 非敏感原因码（绝不包含屏幕原文），供识屏日志定位具体命中的门禁规则。 */
    fun rejectScreenReason(pkg: String, text: String): String = when {
        AlipayHomeGuard.matches(pkg, text) -> "alipayHome"
        WechatNonPaymentPageGuard.shouldSkip(pkg, text) -> "wechatNonPay"
        else -> rejectReason(text)
    }
    /**
     * v1.7.9：节点文本被 `rejectScreen` 拦截时，是否连「截图 OCR 复核」都不允许做？
     *
     * 背景：淘宝等页面无障碍节点读到的是**底层订单列表残留节点**（带「全部订单 / 待付款」tab 词），
     * 而屏幕上真实画的是单笔「交易成功」详情。旧实现一见节点含 `待付款` 就在最前端静默 return，
     * 永远走不到截图 OCR。
     *
     * 安全边界：这里只对「绝不能拍」的页面返回 true（密码/支付现场、通知栏、微信聊天与首页守卫、硬收银台密码）。
     * 疑似列表/待付款的节点文本**允许截图复核**，但最终裁决仍由截图 OCR 得到的真实像素文本再过完整
     * `rejectScreen(ocrText)` —— 真列表/真待付款页截图出来还是列表/待付款，照样被拦，不会误记。
     */
    fun blockBeforeScreenshot(pkg: String, text: String): Boolean {
        if (text.isBlank()) return false
        if (AlipayHomeGuard.matches(pkg, text) || WechatNonPaymentPageGuard.shouldSkip(pkg, text)) return true
        if (PaymentSceneSilencer.shouldSilence(text) || ForegroundShadeGuard.shouldSkip(text)) return true
        val compact = text.filterNot { it.isWhitespace() }
        return listOf("输入支付密码", "请输入密码", "按住说话", "输入消息").any { it in compact }
    }

    fun reject(text: String): Boolean = rejectReason(text).isNotEmpty()

    fun rejectReason(text: String): String {
        if (text.isBlank()) return "" // 仍可走已授权的截图通道
        val normalized = OcrTextNormalizer.normalize(text)
        val lines = normalized.lines().map { it.trim() }
        val compact = lines.filterNot { unrelated.matches(it) }.joinToString("").filterNot { it.isWhitespace() }
        if (checkout.any { it in compact }) return "checkout"
        if (promo.containsMatchIn(compact)) return "promo"
        if (WechatReceipt.isPendingFee(compact)) return "pendingFee"
        if ("立即购买" in compact) {
            val hasComplete = complete.any { it in compact }
            val hasAnchor = hasOrderAnchor(normalized, compact) || PaidAmount.resolved(normalized) != null
            if (!(hasComplete && hasAnchor)) return "buyNow"
        }
        if (PaidAmount.isAggregate(compact) && lines.none {
                !PaidAmount.isAggregate(it) && PaidAmount.resolved(it) != null
            }) return "aggregate"
        if (lines.firstOrNull { it.isNotBlank() } in setOf("常见问题", "帮助中心", "支付帮助", "商品详情", "购物车")) return "helpTitle"
        if (paidLine.findAll(normalized).take(2).count() > 1 &&
            lines.count { it in complete } >= 2) return "multiPaidLine"
        blocked.firstOrNull { it in compact }?.let { return "blockedWord:$it" }
        if (PaymentSceneSilencer.shouldSilence(text)) return "silence"
        if (ForegroundShadeGuard.hasShadeMarkers(normalized) &&
            (!WechatReceipt.isDetail(normalized) || "通知：" in text || "通知:" in text)) return "shade"
        if (UiChromeText.isBillListPage(normalized)) return "billList"
        if (PaidAmount.unsafe(normalized)) return "unsafeAmount"
        if (normalized.lineSequence().any { it.trim() in listTitles } &&
            normalized.lineSequence().count { MoneyKey.fenOf(it) != null } > 1 &&
            detail.none { it in compact } && !WechatReceipt.isDetail(normalized) &&
            listOf("当前状态", "交易单号", "商户单号", "商户全称", "支付时间").none { it in compact }) return "listTitles"
        return ""
    }

    fun isCashier(pkg: String, text: String): Boolean =
        com.azu.bookkeeper.automation.dedup.PaymentOrderSession.isPaymentApp(pkg) &&
            PaymentEntryGuard.isEntryLike(text) && !WechatNonPaymentPageGuard.shouldSkip(pkg, text) &&
            PaymentScreenRecognizer.classify(pkg, "", text).screen == PaymentScreen.ENTRY

    fun hasEvidence(text: String): Boolean {
        if (PaymentEvidence.hasEvidence(text) || "实付" in text || WechatReceipt.matches(text)) return true
        val compact = text.filterNot { it.isWhitespace() }
        return PaymentEvidence.hasEvidence(compact) ||
            PaymentEvidence.KIND_SUCCESS_WORD in PaymentEvidence.evidenceKinds(compact) ||
            "成功付款" in compact || "订单详情" in compact
    }

    /** 商品说明、收款方或订单号单独配一个价格并不证明付款。 */
    fun canSubmit(recognition: PaymentScreenRecognizer.Recognition, text: String, packageName: String = ""): Boolean {
        if (recognition.direction == BillDirection.NEUTRAL || recognition.reason.startsWith("chat") ||
            AlipayHomeGuard.matches(packageName, text) || WechatNonPaymentPageGuard.shouldSkip(packageName, text)) return false
        if (PaymentScreenRecognizer.normalizePackage(packageName) in ConsAppOrderRecognizer.shopping)
            return shoppingReceipt(text)
        if (text.isBlank() || recognition.screen == PaymentScreen.ENTRY || reject(text)) return false
        if (recognition.reason.startsWith("chat") || RefundPageGuard.isRefundPage(text)) return false
        // 消费 App 订单三条件识别器命中的订单详情（含携程/饿了么/肯德基，以及被通用「订单详情」关键词抢先判为 DETAIL 的肯德基）直接放行。
        if (recognition.reason.startsWith("consAppOrder:") && recognition.screen == PaymentScreen.SUCCESS) return true
        if (packageName in ConsAppOrderRecognizer.CONS_APP_PACKAGES &&
            packageName !in ConsAppOrderRecognizer.shopping &&
            ConsAppOrderRecognizer.isConsAppOrder(packageName, text)
        ) return true
        if (recognition.screen == PaymentScreen.SUCCESS && !recognition.reason.startsWith("className:") &&
            recognition.reason != "keyword:微信支付" && recognition.reason != "keyword:已完成"
        ) {
            return true
        }
        val compact = text.filterNot { it.isWhitespace() }
        if ("成功付款" in compact || "已到账" in compact ||
            PaymentEvidence.KIND_SUCCESS_WORD in PaymentEvidence.evidenceKinds(compact.replace("已完成", ""))) return true
        if (complete.any { it in compact } && "实付" in compact) return true
        if (listOf("支付时间", "付款时间", "交易时间").any { it in compact } &&
            (detail.any { it in compact } || paidFields.drop(4).any { it in compact })) return true
        if (WechatReceipt.matches(text)) return true
        return detail.any { it in compact } && "订单详情" !in compact && listOf("当前状态", "付款方式", "支付方式", "商户全称", "交易对方")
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
