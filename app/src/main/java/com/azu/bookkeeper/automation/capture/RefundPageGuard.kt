package com.azu.bookkeeper.automation.capture

/**
 * 退款页面否定门禁（修复「退款被识屏记成新收入」）。
 *
 * 为什么需要：
 * 冻结文件 [PaymentScreenRecognizer] 用「已到账 / 已存入零钱 / 收款到账」判收入方向，
 * 而微信、支付宝的退款到账页恰好也有这些词；其 transferHit() 又不检查「已退款」这类
 * 否定词（NEGATIVE 只用于降置信度，不参与方向）。结果是退款成功页被判成 INCOME，
 * 经 CaptureCoordinator 落成一笔全新的收入账单——既与真实收支不符，也和项目已有的
 * 「资金往来 → 退款管理」正规入口重复。
 *
 * 冻结文件 SHA 被静态脚本钉住，不能改词表。因此本对象只做否定：在方向转换为
 * BillType 的唯一汇流点（CaptureCoordinator）以及摇一摇、微信兜底支路加一道闸门。
 * 命中退款页一律不自动记账，把登记权交回用户；符合「宁可漏记不可错记」。
 *
 * 判定只用页面文本，不针对某个商户做特调；字符串 contains，不用正则（无 ICU 兼容风险）。
 */
object RefundPageGuard {

    /** 退款完成态 / 中间态。中间态同样不自动记账——退款尚未落地，金额不可信。 */
    private val REFUND_HINTS = listOf(
        "退款成功", "退款到账", "退款已到账", "已到账的退款",
        "已退款", "已经退款", "已原路退回", "原路退回", "已退回",
        "退回零钱", "退回余额", "退款完成", "退款金额",
        "退款中", "退款申请", "申请退款", "待退款"
    )

    /**
     * 真实收款页的 UI 结构词，优先级高于退款词。
     * 刻意不收「收款方 / 收款成功」——退款详情页会引用原收款方与原收款状态，
     * 收进来会让真正的退款页逃过门禁。
     */
    private val COLLECT_UI_HINTS = listOf(
        "二维码收款", "收款码", "微信收款", "商户收款", "当面收款"
    )

    /** 页面是否是退款相关页面，不应作为新交易自动入账。 */
    fun isRefundPage(text: String): Boolean {
        if (text.isBlank()) return false
        // 去空白后匹配，避免节点读屏把「退款 成功」拆成两行导致漏判
        val compact = buildString {
            text.forEach { ch ->
                if (ch != ' ' && ch != '\n' && ch != '\r' && ch != '\t') append(ch)
            }
        }
        if (compact.isBlank()) return false
        if (COLLECT_UI_HINTS.any { compact.contains(it) }) return false
        return REFUND_HINTS.any { compact.contains(it) }
    }

    /** 语义别名：供方向判定处调用，读起来更贴合调用点。 */
    fun shouldSkipAutoRecord(text: String): Boolean = isRefundPage(text)
}
