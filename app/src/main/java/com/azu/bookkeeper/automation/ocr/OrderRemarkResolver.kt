package com.azu.bookkeeper.automation.ocr

import com.azu.bookkeeper.core.SafeRegex

/**
 * v1.7.9：订单/消费详情页备注兜底与假商户清洗（纯函数，可 JVM 单测）。
 *
 * 真机暴露的问题：
 * - 1688 把类名行「WVUCWebView」当商户，账本备注变成 WVUCWebView；
 * - 抖音把「692066... |复制」订单号行当商户，备注变成一串单号+「复制」；
 * - 部分消费订单页（肯德基、饿了么、携程）抽不到规范「商品说明」标签，备注为空或噪声。
 *
 * 原则：只清洗与补全「看起来像店铺/商品标题」的行，不编造；剥掉「复制」「品牌>」「闪购 」等
 * UI 装饰，遇到长数字串 / WebView 类名 / 状态栏 / 按钮文案一律丢弃。
 */
object OrderRemarkResolver {

    private val longDigits = SafeRegex.of("""[0-9]{7,}""")
    private val badgeNoise = SafeRegex.of("""^[一-龥]{1,2}[0-9]{2,3}$""")
    private val shopTailTokens = listOf("品牌", "自营", ">", "＞", "›", "〉", "◎")
    private val priceTail = SafeRegex.of("""[ \t]*[¥￥][0-9.,]+.*$""")
    private val countTail = SafeRegex.of("""[ \t]*[×xX][0-9]+.*$""")
    private val shopPrefixes = listOf("闪购 ", "闪购", "自营 ", "唯品会自营 ", "百亿补贴•", "百亿补贴 ", "百亿补贴")

    private val badMerchantExact = setOf(
        "品牌", "自营", "秒杀", "分享", "客服", "更多", "详情", "回O", "回o", "完成", "交易成功",
        "已完成", "交易完成", "订单已完成", "已签收", "待付款", "待发货",
        "加入购物车", "再买一单", "立即购买", "去支付", "立即付款", "确认收货", "申请退款",
        "去评价", "分享商品", "联系商家", "实付款", "实付"
    )
    private val badMerchantPrefixes = listOf("收款方", "付款方", "商户", "］", "]")
    private val shopLineHints = listOf("品牌>", "品牌＞", "品牌〉", "自营")

    private val badShopWords = listOf(
        "订单", "单号", "编号", "优惠", "实付", "合计", "退款", "退货", "退订", "申请", "物流",
        "快递", "地址", "收货", "送至", "号码", "客服", "支付", "承诺", "保障", "规则", "无理由", "退",
        "价格", "详情", "全部", "查看", "服务", "发票", "评价", "更多", "售后", "门店指引", "收藏"
    )
    private val shopMarkers = listOf(
        "旗舰店", "专卖店", "专营店", "餐厅", "饭店", "酒家", "火锅", "咖啡", "超市", "便利",
        "玩具厂", "工厂", "的店", "公司", "餐饮", "烘焙", "茶庄", "面馆"
    )

    private val badGoodsWords = listOf(
        "订单", "单号", "编号", "实付", "合计", "优惠", "原价", "立减", "满减", "最高减",
        "支付", "付款", "退款", "退货", "退换", "退订", "申请", "物流", "快递", "地址", "收货",
        "送至", "客服", "保障", "承诺", "规则", "查看", "详情", "复制", "价格", "数量", "共",
        "份数", "成交价", "已到达", "全额退", "满意吗", "打赏", "时间", "日期", "星期", "状态", "已签收", "已发货", "交易", "发票",
        "积分", "会员", "权益", "服务", "品牌>", "自营", "秒杀", "百亿补贴", "新人",
        "立享", "新客", "退改", "联系", "请确认", "已放至", "快照", "已下架", "开票",
        "好评", "下单", "进店", "到手", "专送", "门店", "指引",
        "已完成", "交易完成", "加入购物车", "购物车", "再买一单", "立即购买"
    )

    /** 清洗候选商户：类名、WebView 容器名、长单号行、复制按钮行、UI 文案一律判空。 */
    fun cleanMerchant(value: String): String {
        val v = value.trim(' ', '\t', '：', ':', '>', '＞', '›', '〉', '》', '|', '｜', '。', '•', '·')
        if (v.length !in 2..40) return ""
        if (v in badMerchantExact) return ""
        if (v.endsWith("订单") || v == "订单详情" || v == "我的订单") return ""
        if (badgeNoise.matches(v)) return ""
        if (v.startsWith("去着看") || v.startsWith("去看看") || v.startsWith("相似款")) return ""
        if (v.contains("成交价") || v.contains("已到达")) return ""
        if (v.contains("好评") || v.contains("万人") || v.contains("复购") || v.contains("换机补贴") || v.contains("专享")) return ""
        if (SafeRegex.of("""共[0-9]+件""").containsMatchIn(v)) return ""
        if (badMerchantPrefixes.any { v.startsWith(it) } && !v.startsWith("商户全称")) return ""
        if (v.contains("无糖")) return ""
        if (v.contains("webview", ignoreCase = true) || v.contains("复制")) return ""
        if (longDigits.containsMatchIn(v)) return ""
        if (v.contains("订单号") || v.contains("订单编号") || v.contains("单号")) return ""
        // 状态栏网速 / 时钟 / 符号噪声行（如「3.00 5G」「2.00 5G」「00:50 30回o」「③0回0」）
        if (v.contains("5G") || v.contains("4G") || v.contains("KB/S") || v.contains("¥") || v.contains("￥")) return ""
        if (SafeRegex.of("""[0-9]{1,2}:[0-9]{2}""").containsMatchIn(v)) return ""
        if (SafeRegex.of("""^[0-9.\s]+[A-Za-z/]*""").containsMatchIn(v)) return ""
        if (v.count { it in '0'..'9' } >= 2 && SafeRegex.of("""^[0-9O○◎•o回0③.\s]+$""").matches(v)) return ""
        if (UiChromeText.isUiChrome(v)) return ""
        return v
    }

    private fun cleanShopLine(raw: String): String {
        var t = priceTail.replace(raw, "").trim()
        t = t.removePrefix("闪购 ").removePrefix("闪购").removePrefix("唯品会自营")
        for (p in shopPrefixes) {
            if (p.isNotBlank() && t.startsWith(p)) {
                t = t.removePrefix(p).trim()
                break
            }
        }
        val jdSelf = t.indexOf("京东自营")
        if (jdSelf >= 2) t = t.substring(0, jdSelf).trim()
        t = t.trimEnd('…', '⋯', '.').trim()
        var changed = true
        while (changed && t.isNotEmpty()) {
            val before = t
            t = t.trimEnd(' ', '\t', '-', '—', '◎', '.', '…', '⋯')
            for (tok in shopTailTokens) {
                if (t.endsWith(tok)) {
                    t = t.removeSuffix(tok).trimEnd(' ', '\t', '◎')
                    break
                }
            }
            changed = t != before
        }
        return cleanMerchant(t.trimStart('。', '•', '·', '|', '｜')).takeIf { candidate ->
            candidate.length in 2..28 &&
                badShopWords.none { it in candidate } &&
                !candidate.all { it.isDigit() }
        }.orEmpty()
    }

    private fun isShopLine(line: String): Boolean {
        val cleaned = cleanShopLine(line)
        if (cleaned.isEmpty()) return false
        return shopMarkers.any { it in cleaned } ||
            (cleaned.contains("店") && cleaned.length in 3..24) ||
            cleaned.endsWith("厂") ||
            (shopLineHints.any { it in line } && cleaned.length in 2..24)
    }

    private fun cleanGoodsText(raw: String, merchant: String): String {
        var v = raw.trim()
            .substringBefore("¥").substringBefore("￥").substringBefore("出行凭证")
            .trim(' ', '\t', ':', '：', '-', '—', '·', '|', '，', ',', '(', '（', '］', ']', '[')
        v = countTail.replace(v, "").trim()
        v = v.replace("（已使用）", "").replace("(已使用)", "")
            .replace("（已使用）", "").trim(' ', '-', '—')
        if (v.contains("当日")) v = v.substringBefore("当日").trimEnd('-', '—', ' ')
        v = v.trim(' ', '-', '—', '·', '.', '。', '|', '>', '＞', '…')
        if (v.length !in 3..40 || v == "无误") return ""
        if (badgeNoise.matches(v)) return ""
        if (v.none { it.isLetter() }) return ""
        if (longDigits.containsMatchIn(v)) return ""
        if ("http" in v.lowercase() || "www." in v.lowercase() || ".com" in v.lowercase() ||
            ".cn" in v.lowercase() || "/bill/" in v.lowercase()
        ) return ""
        if (v.startsWith("收款方") || v.startsWith("付款方") || v.startsWith("商户")) return ""
        if (badGoodsWords.any { it in v }) return ""
        if (UiChromeText.isUiChrome(v)) return ""
        val m = merchant.trim()
        if (m.length >= 2 && v == m) return ""
        return v
    }

    /**
     * 统一收口：先清洗已有 merchant/goods，再在缺失时用页面上的店铺行与商品标题行补齐。
     * 不覆盖原本干净可信的 merchant。
     */
    fun enrich(lines: List<String>, merchant: String, goods: String): Pair<String, String> {
        val cleanLines = lines.map { it.trim() }.filter { it.isNotEmpty() }
        val merchantMissingOrDirty = cleanMerchant(merchant).isBlank()
        var m = cleanMerchant(merchant)
        var g = goods.trim().trimEnd('>', '＞', '›', '〉').trim()
        if (g.contains("复制") || longDigits.containsMatchIn(g) || g.contains("webview", true) ||
            g == "无误" || badGoodsWords.any { it in g } || UiChromeText.isUiChrome(g) || g == m ||
            badgeNoise.matches(g.trim())
        ) {
            g = cleanGoodsText(goods, m)
        }

        val shopIndex = cleanLines.indexOfFirst(::isShopLine)
        val shopName = if (shopIndex >= 0) cleanShopLine(cleanLines[shopIndex]) else ""
        if (m.isBlank() && shopName.isNotBlank()) m = shopName
        if (m.isBlank()) {
            // 页面里重复出现的短名称（如「济南万象城」「沙河恒大餐厅」），大概率是店铺/商户名。
            val freq = cleanLines.mapNotNull { line ->
                cleanMerchant(line).takeIf {
                    it.length in 3..20 && badShopWords.none { w -> w in it } &&
                        !it.contains('，') && !it.contains(',') && !it.contains('。') && it.none { c -> c.isDigit() }
                }
            }.groupingBy { it }.eachCount()
            val repeated = cleanLines.firstOrNull { freq[it] ?: 0 >= 2 }.orEmpty()
            if (repeated.isNotBlank()) m = repeated
        }

        // 契约：原本商户干净、只是没抽到商品名时，保持商品名为空不乱猜；
        // 只有商户本身缺失或脏（如 1688 WVUCWebView、抖音单号+复制）时才从邻近行补商品标题。
        if (g.isBlank() && merchantMissingOrDirty) {
            // 候选 1：店铺行下方 1~5 行内的商品标题行（跳过价格行、小计行、服务标签）
            if (shopIndex >= 0) {
                val end = minOf(cleanLines.size - 1, shopIndex + 8)
                for (j in (shopIndex + 1)..end) {
                    val raw = cleanLines[j]
                    if (raw.startsWith("实付") || raw.startsWith("总实付")) continue
                    val candidate = cleanGoodsText(raw, m)
                    if (candidate.length >= 6) {
                        g = candidate
                        break
                    }
                }
            }
            // 候选 2：含 ¥ 价格的商品标题行，或该价格行前后 2 行内的长标题行
            if (g.isBlank()) {
                for ((i, raw) in cleanLines.withIndex()) {
                    if (!raw.contains('¥') && !raw.contains('￥')) continue
                    val inline = cleanGoodsText(raw, m)
                    if (inline.length >= 5) {
                        g = inline
                        break
                    }
                    for (k in listOf(i + 1, i - 1, i + 2, i - 2)) {
                        val neighbor = cleanLines.getOrNull(k) ?: continue
                        if (neighbor.contains('¥') || neighbor.contains('￥') || neighbor.contains('，') || neighbor.contains(',')) continue
                        val c = cleanGoodsText(neighbor, m)
                        if (c.length >= 6) {
                            g = c
                            break
                        }
                    }
                    if (g.isNotBlank()) break
                }
            }
            // 候选 3：门票 / 套餐类标题行（携程门票、餐饮团购等没有紧邻 ¥ 标题行的页面）
            if (g.isBlank()) {
                val kw = listOf("门票", "成人票", "双人餐", "超值套餐")
                for (raw in cleanLines.take(35)) {
                    if (kw.none { it in raw }) continue
                    val c = cleanGoodsText(raw, m)
                    if (c.length >= 6) {
                        g = c
                        break
                    }
                }
            }
        }
        return m to g
    }
}
