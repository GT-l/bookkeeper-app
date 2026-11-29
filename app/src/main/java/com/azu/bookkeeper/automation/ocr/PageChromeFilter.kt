package com.azu.bookkeeper.automation.ocr

/**
 * v1.3.27：页面装饰行过滤（借鉴 Umi-OCR 的「忽略区域」思路）。
 *
 * 真机账单页里，商户名周围长期混着三类与交易无关的文字：
 * 1. **页脚署名**：`本服务由财付通提供`、`财付通提供技术支持`、`版权所有`；
 * 2. **营销位**：`立减金已抵扣`、`满 30 减 5`、`积分兑换`、`限时加赠`；
 * 3. **按钮与条款**：`联系客服`、`投诉`、`长按识别小程序`、`用户协议`、`隐私政策`。
 *
 * 这些行一旦被当成商户候选，就会得到「财付通提供技术支持」这种账单，
 * 比留空更糟。以前是零散地塞在各自的 NOISE / UI 词表里，这里统一收口，
 * 让「找不到商户」和「找到了但不是商户」用同一份定义。
 *
 * 判定只做「是否装饰行」，不参与「是不是商户」的正向判断——
 * 因此新增词条只会更保守，不会让任何一笔记账变多。
 */
object PageChromeFilter {

    /** 页脚署名 / 版权。 */
    private val FOOTER = listOf(
        "提供技术支持", "本服务由", "版权所有", "保留所有权利", "技术支持：",
        "Powered by", "All rights reserved", "All Rights Reserved"
    )

    /** 客服 / 投诉 / 反馈入口。 */
    private val SERVICE_ENTRY = listOf(
        "联系客服", "在线客服", "客服电话", "投诉", "举报", "意见反馈", "帮助中心"
    )

    /** 营销 / 优惠位。保留完整词组，避免把商户名里的「优惠」二字误伤。 */
    private val PROMOTION = listOf(
        "立减金", "已抵扣", "满减", "满赠", "抽奖", "积分兑换", "限时加赠",
        "领券", "用券", "优惠券", "代金券", "红包封面", "开通会员", "立即领取"
    )

    /** 小程序 / 公众号引流。 */
    private val MINI_PROGRAM = listOf(
        "长按识别", "扫一扫", "关注公众号", "打开小程序", "前往小程序", "使用小程序"
    )

    /** 条款链接。 */
    private val TERMS = listOf(
        "用户协议", "服务协议", "隐私政策", "隐私协议", "Terms of Service", "Privacy Policy"
    )

    private val ALL: List<String> = FOOTER + SERVICE_ENTRY + PROMOTION + MINI_PROGRAM + TERMS

    /** 是否是页面装饰行（页脚 / 营销 / 按钮 / 条款）。 */
    fun isChrome(text: String): Boolean {
        if (text.isBlank()) return false
        val value = text.trim()
        if (ALL.any { value.contains(it, ignoreCase = true) }) return true
        // 「满 30 减 5 可用」中间带空格与数字，词表匹配不到；
        // 要求「满 + 减 + 数字」同时出现，避免误伤「满记甜品」这类招牌（没有「减」字）。
        return value.contains('满') && value.contains('减') && value.any { it.isDigit() }
    }
}
