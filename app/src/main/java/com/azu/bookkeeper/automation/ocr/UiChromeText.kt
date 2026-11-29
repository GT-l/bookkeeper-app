package com.azu.bookkeeper.automation.ocr

/**
 * v1.3.29：页面「非商户文案」识别（纯函数，可 JVM 单测）。
 *
 * 真机日志（realme RMX3888 / 2026-11-29 10:28，v1.3.28 实跑）：
 * ```
 * 识别成功 amount=1000 merchant=账单已存在   原文=账单已存在|10:28|全部账单|X|腾訊WorkBuddy|-10.00
 * 识别成功 amount=1600 merchant=了解商品详情> 原文=10:28|Y16.00|全部账单|X|Apple|-16.00
 * 识别成功 amount=1600 merchant=仍记该笔     原文=10:28|购物支出|仍记该笔|重复账单不计入统计|-416.00|Apple
 * 识别成功 amount=1600 merchant=秒杀         原文=打开团购详情,按钮|团购头图|...
 * ```
 * 这些都不是商户名，而是**页面提示 / 按钮 / 促销标签 / 列表标题**，并且都成功自动入账了
 * （billId 88/89/90）。根因是「居中带里第一个看起来像文字的行」没有排除 UI 文案。
 *
 * 这里按**语义类别**收口，不为某个页面写特例：
 * 1. 动作 / 按钮（了解、查看、仍记、发起、…、带 `>` 的链接）；
 * 2. 提示 / 状态（已存在、不计入、已记过、已签收、待发货、…）；
 * 3. 促销 / 价格标签（秒杀、限时省、券后价、新人价、…）；
 * 4. 账单**列表页**（全部账单 / 购物支出 / 收支明细 …）不该自动记一笔：
 *    列表里有多笔金额，取哪一笔都是猜，违反「宁可漏记不可错记」。
 *
 * 只做排除与拦截，不产生任何新的商户候选，因此不会让记账变多。
 */
object UiChromeText {

    /** 按钮 / 链接的动作词：祈使句，不会是实体名。 */
    private val ACTION_WORDS = listOf(
        "了解", "查看", "打开", "立即", "仍记", "发起", "确认", "返回", "联系",
        "申请", "再次", "分享", "点击", "长按", "滑动", "选择", "前往", "进入",
        "使用", "继续", "去支付", "去结算", "去看看"
    )

    /** 提示 / 状态文案。 */
    private val STATUS_WORDS = listOf(
        "已存在", "不计入", "重复账单", "已跳过", "已记过", "已忽略", "未识别",
        "暂无", "加载中", "使用中", "状态栏", "通知：", "已领取", "已签收",
        "待发货", "待收货", "已退款", "支付失败", "关闭", "取消"
    )

    /** 促销 / 价格标签（不是商户，也不是本次实付）。 */
    private val PROMO_WORDS = listOf(
        "秒杀", "限时省", "券后价", "新人价", "到手价", "优惠价", "原价",
        "立减", "满减", "包邮", "赠品", "拼团", "折扣价", "划线价", "新人专享"
    )

    /** 链接 / 按钮的结构标记。 */
    private val UI_SYMBOLS = listOf(">", "<", "按钮", "→", "｜详情")

    /** 明确是「账单列表」而不是单笔凭据的文案。 */
    private val LIST_PAGE_MARKERS = listOf(
        "全部账单", "账单列表", "账单明细", "账单记录", "购物支出",
        "本月支出", "收支明细", "交易记录", "我的账单", "账单总览"
    )

    /** 单笔账单详情 / 支付凭据的强字段：出现这些就说明不是列表页。 */
    private val SINGLE_BILL_MARKERS = listOf(
        "当前状态", "支付时间", "商户全称", "商品说明", "交易单号", "收单机构",
        "账单详情", "订单详情", "交易详情", "转账单号", "商品名称", "收款方", "付款方"
    )

    /** 明确的「本次应付」标签，收银台缓存只允许从这些行取金额。 */
    private val PAYMENT_AMOUNT_LABELS = listOf(
        "实付", "应付", "支付金额", "付款金额", "订单金额", "合计", "需付款", "待支付金额"
    )

    private val AMOUNT_TOKEN = com.azu.bookkeeper.core.SafeRegex
        .of("[0-9][0-9,]*(?:\\.[0-9]{1,2})?")

    /** 这行是不是 UI / 提示 / 促销文案，不能当商户或商品名。 */
    fun isUiChrome(text: String): Boolean {
        val value = text.trim()
        if (value.isEmpty()) return true
        if (UI_SYMBOLS.any { value.contains(it) }) return true
        if (ACTION_WORDS.any { value.contains(it) }) return true
        if (STATUS_WORDS.any { value.contains(it) }) return true
        if (PROMO_WORDS.any { value.contains(it) }) return true
        return false
    }

    /** 促销 / 物流状态行里的数字不是本次实付。 */
    fun isPromoPriceLine(text: String): Boolean {
        val value = text.trim()
        if (value.isEmpty()) return false
        if (PROMO_WORDS.any { value.contains(it) }) return true
        return listOf("已签收", "待发货", "待收货", "配送中", "使用中", "通知：", "状态栏")
            .any { value.contains(it) }
    }

    /**
     * 是否像「账单列表页」：有列表标题，且没有任何单笔凭据字段。
     *
     * 列表页一屏有多笔金额（日志里 `-10.00 / -16.00 / -416.00` 同时出现），
     * 摇一摇在列表页取到任何一个数字都会记成错账。命中的页面一律不自动记账，
     * 提示用户点开单笔账单详情再识屏。
     */
    fun isBillListPage(text: String): Boolean {
        if (text.isBlank()) return false
        val hasListMarker = LIST_PAGE_MARKERS.any { text.contains(it) }
        if (!hasListMarker) return false
        return SINGLE_BILL_MARKERS.none { text.contains(it) }
    }

    /**
     * 从收银台文本里找「本次应付」金额。
     *
     * 旧逻辑用 `firstMoneyKey()` 扫整页第一个 `¥` 或小数，日志里把
     * `秒杀 57.8 / 限时省92.21元 / 券后价` 缓存成 `fen=4990`，成功页缺金额时会被补进账本。
     * 现在只认带明确支付标签、且不是促销行的数字。
     */
    fun paymentAmountFrom(lines: List<String>): String? {
        for (line in lines) {
            if (isPromoPriceLine(line)) continue
            if (PAYMENT_AMOUNT_LABELS.none { line.contains(it) }) continue
            val symbolIndex = line.indexOfFirst { it == '¥' || it == '￥' }
            val start = if (symbolIndex >= 0) symbolIndex + 1 else 0
            val tail = line.substring(start)
            val token = AMOUNT_TOKEN.find(tail)?.value.orEmpty()
            if (token.isEmpty()) continue
            // 纯整数且行里有量词（共N件）→ 是数量，不是金额
            if (!token.contains('.') &&
                listOf("件", "个", "数量", "×", "共").any { line.contains(it) }
            ) continue
            return token
        }
        return null
    }
}
