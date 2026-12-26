package com.azu.bookkeeper.automation.capture

/**
 * v1.6.0：支付中间页（收银台 / 确认付款）兜底门禁。
 *
 * 真机问题：支付宝付款时「支付页面 / 支付成功页 / 账单页」各记一笔，第一笔就发生在
 * 钱还没扣走的支付页面。冻结词表 [PaymentScreenRecognizer] 的 ENTRY 分支本来不提交，
 * 但页面结构变化（自绘收银台 / OCR 兜底 / 类名不匹配）时会落到 UNKNOWN，
 * 而 UNKNOWN + 页面含金额会被 `looksLikeReceipt` 当作「最终页」提交。
 *
 * 这里用结构判据补一道闸：**没有完成态证据、却有明显收银台字段**的页面一律不提交。
 * 只拦「中间页」，成功页 / 账单详情页带完成态或详情字段，直接放行。
 */
object PaymentEntryGuard {

    /** 收银台 / 确认付款页的结构字段。 */
    private val ENTRY_CUES = listOf(
        "确认付款", "确认支付", "立即支付", "立即付款", "请输入支付密码", "输入支付密码",
        "付款方式", "支付方式", "待支付", "待付款", "收银台", "付款码", "向商家付款",
        "请付款", "支付金额", "订单金额", "选择付款方式", "指纹支付", "免密支付"
    )

    /** 完成态 / 账单详情字段：出现任意一个就说明不是中间页。 */
    private val FINAL_CUES = listOf(
        "支付成功", "付款成功", "成功付款", "交易成功", "已支付", "支付完成", "付款完成",
        "已付款", "已扣款", "扣款成功", "消费成功", "已消费", "收款成功", "转账成功",
        "已收钱", "已收款", "对方已收款",
        "已存入", "账单详情", "交易详情", "订单详情", "交易单号", "商户单号", "支付时间",
        "商品说明", "转账单号", "订单编号"
    )

    fun isEntryLike(text: String): Boolean {
        if (text.isBlank()) return false
        val compact = text.filterNot { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }
        if (FINAL_CUES.any { compact.contains(it) } || WechatReceipt.isPaidFee(compact)) return false
        return ENTRY_CUES.any { compact.contains(it) }
    }
}
