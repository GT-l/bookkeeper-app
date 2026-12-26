package com.azu.bookkeeper.automation.ocr

import com.azu.bookkeeper.core.SafeRegex

/** 结构化标签只向同行或紧邻的下一行取值，避免把物流、订单号、手机号写进备注。 */
object ReceiptDetails {
    private val seller = listOf("店铺名称", "店铺名", "店铺", "商家名称", "商户名称", "收款商户", "交易对方", "收款方", "付款方", "付款人", "收款人", "对方昵称", "转账对象", "商家")
    private val item = listOf("商品名称", "商品标题", "商品说明", "订单内容", "交易说明", "转账说明", "转账备注", "付款备注", "收款备注", "收款理由", "商品名", "用途")
    private val invalid = SafeRegex.of("""[¥￥]|[0-9]{7}|订单号|交易单号|流水号|快递|收货地址|联系商家|付款方式|支付方式|点击查看|支付时间|立即购买|实付金额|支付成功|交易成功|优惠券|^原价""")
    private val amountSuffix = SafeRegex.of("""[ \t]*[¥￥][0-9.,]+.*$""")
    private val transfer = SafeRegex.of("""^(?:你已向|您已向|向|付款给|转账给|来自)[ ]*(.{2,32}?)(?:付款|支付|转账|收款|的转账|的红包|[¥￥])""")
    private fun clean(raw: String): String {
        val value = raw.substringBefore('，').substringBefore('。').replace(amountSuffix, "").trim(' ', '：', ':', '>', '›')
        return value.takeIf { it.length in 2..40 && it.any(Char::isLetter) &&
            it !in seller && it !in item && !invalid.containsMatchIn(it) && !UiChromeText.isUiChrome(it) }.orEmpty()
    }
    private fun value(lines: List<String>, labels: List<String>): String {
        for ((index, line) in lines.withIndex()) {
            val label = labels.firstOrNull { line.startsWith(it) } ?: continue
            val rest = line.drop(label.length)
            if (rest.isNotEmpty() && rest.first() !in " :：\t") continue
            val field = rest.trim(' ', '：', ':', '\t').ifBlank { lines.getOrNull(index + 1).orEmpty() }
            clean(field).takeIf { it.isNotEmpty() }?.let { return it }
        }
        return ""
    }
    fun merchant(lines: List<String>): String = value(lines, seller).ifBlank {
        lines.firstNotNullOfOrNull { transfer.find(it)?.groupValues?.get(1)?.let(::clean) }.orEmpty()
    }
    fun goods(lines: List<String>, merchant: String): String = value(lines, item).takeUnless { it == merchant }.orEmpty()
}
