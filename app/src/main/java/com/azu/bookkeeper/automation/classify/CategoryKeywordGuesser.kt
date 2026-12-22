package com.azu.bookkeeper.automation.classify

/**
 * v1.6.2：按页面文字粗归类的共享词表（纯函数，无 Android 依赖）。
 *
 * 背景：自动识屏（CaptureCoordinator）以前只认数据库里 categoryId>0 的分类规则，
 * 种子规则里的通用商家词（滴滴 / 高德 / 美团…）categoryId 全是 0，不会参与分类，
 * 结果打车订单直接落进默认分类「其他支出」；而手动识屏（AutoRecordUseCase）另有一套
 * 关键词表却没和自动链路共享。
 *
 * v1.6.3（R09）：按「商户优先 + 明确业务词优先 + 单字降权」打分：
 * - 先剥离页面导航文案（返回首页 / 查看订单页面 / 订单详情 等），避免「页面」的「面」
 *   把滴滴订单抢去餐饮；
 * - 多字业务词权重远高于单字（「药店」压过「店」），单字仅作兜底；
 * - 首行（通常是商户名）加权；
 * - 多个分类并列最高分时视为冲突，返回 null 交给调用方走默认分类 / 用户确认，
 *   不再按词表顺序硬抢。
 */
object CategoryKeywordGuesser {

    data class Guess(val categoryKeyword: String, val matchedHint: String)

    private val CATERING = listOf(
        "餐", "饭", "食", "咖啡", "奶茶", "茶", "火锅", "烧烤", "面", "粉", "饺",
        "肯德基", "麦当劳", "星巴克", "瑞幸", "蜜雪", "喜茶", "奈雪", "汉堡", "寿司",
        "烘焙", "小吃", "外卖", "饿了么", "美团外卖", "拉面", "米线", "面馆", "拌面", "炒面"
    )
    private val SHOPPING = listOf(
        "超市", "便利", "商场", "百货", "购物", "旗舰店", "专营店", "店",
        "淘宝", "天猫", "京东", "拼多多", "唯品会"
    )

    /**
     * 交通 / 出行。v1.6.2 补齐网约车与出行平台品牌：
     * 打车订单常只写「滴滴出行」「高德打车」「花小猪」「曹操出行」「T3出行」，
     * 旧表只有「滴滴 / 打车 / 出租」，高德/花小猪/T3 这类会漏成「其他支出」。
     */
    private val TRANSPORT = listOf(
        "滴滴", "打车", "出租", "网约车", "顺风车", "出行", "高德", "花小猪",
        "曹操", "首汽", "T3出行", "神州专车", "阳光出行", "享道", "如祺",
        "地铁", "公交", "高铁", "火车", "加油", "停车", "航空", "机票",
        "高速", "过路费", "ETC", "共享单车", "哈啰", "青桔", "快车", "专车", "拼车"
    )
    private val FUN = listOf("电影", "游戏", "娱乐", "KTV", "音乐", "视频", "网吧", "剧本", "密室")
    private val MEDICAL = listOf(
        "药店", "药房", "医药", "药品", "医院", "诊所", "体检", "口腔", "眼科", "挂号", "药"
    )
    private val LIVING = listOf("话费", "宽带", "流量", "电费", "水费", "燃气", "物业", "快递")

    private val GROUPS: List<Pair<String, List<String>>> = listOf(
        "餐饮" to CATERING,
        "购物" to SHOPPING,
        "交通" to TRANSPORT,
        "娱乐" to FUN,
        "医疗" to MEDICAL,
        "生活" to LIVING
    )

    /**
     * 页面导航 / 通用按钮文案：只参与「读屏整页文字」时会被误当业务词（如「页面」的「面」）。
     * 按长词优先剥离，避免只删掉其中一部分。
     */
    private val CHROME_PHRASES = listOf(
        "返回首页", "查看订单页面", "查看订单", "订单详情", "全部订单", "账单详情",
        "返回上一页", "返回", "首页", "页面", "详情", "完成", "确定", "取消",
        "关闭", "更多", "刷新", "上一页", "下一页", "加载中", "已选中", "去支付"
    )

    /** 返回建议的分类名关键词（与默认分类名同口径）与命中的线索词。 */
    fun guess(text: String): Guess? {
        if (text.isBlank()) return null
        val lines = cleanLines(text)
        if (lines.isEmpty()) return null

        var bestCategory: String? = null
        var bestScore = 0
        var bestHint = ""
        var tied = false

        for ((category, hints) in GROUPS) {
            var categoryScore = 0
            var categoryHint = ""
            hints.forEach { hint ->
                for ((lineIndex, line) in lines.withIndex()) {
                    if (!line.contains(hint, ignoreCase = true)) continue
                    val score = scoreOf(hint, lineIndex)
                    if (score > categoryScore) {
                        categoryScore = score
                        categoryHint = hint
                    }
                }
            }
            if (categoryScore <= 0) continue
            when {
                categoryScore > bestScore -> {
                    bestScore = categoryScore
                    bestCategory = category
                    bestHint = categoryHint
                    tied = false
                }
                categoryScore == bestScore -> tied = true
            }
        }

        if (bestCategory == null || tied) return null
        return Guess(bestCategory, bestHint)
    }

    /** 在用户现有分类里按名字粗匹配（复用两类链路原有口径）。 */
    fun matchCategoryId(
        text: String,
        categories: List<Pair<Long, String>>
    ): Long? {
        val guess = guess(text) ?: return null
        return categories.firstOrNull { it.second.contains(guess.categoryKeyword) }?.first
    }

    /** 剥离导航文案后的有效行；保留原始顺序，首行用于给商户加权。 */
    private fun cleanLines(text: String): List<String> {
        return text.split('\n')
            .map { raw -> stripChrome(raw).trim() }
            .filter { it.isNotEmpty() && it.any { ch -> ch.isLetterOrDigit() } }
    }

    private fun stripChrome(raw: String): String {
        var line = raw
        CHROME_PHRASES.forEach { phrase -> line = line.replace(phrase, " ") }
        // 残余标点 / 分隔符只影响展示，不参与关键词命中
        return line.trim { it.isWhitespace() || it in "·•|-—:：,，.。!！?？()（）[]【】<>《》/\\" }
    }

    /**
     * 打分：多字明确业务词权重 = 长度 × 2；单字仅 1 分（兜底）。
     * 首行（商户）额外 +2，保证「商户明确时页面其他文案不抢分类」。
     */
    private fun scoreOf(hint: String, lineIndex: Int): Int {
        val base = if (hint.length >= 2) hint.length * 2 else 1
        val merchantBonus = if (lineIndex == 0) 2 else 0
        return base + merchantBonus
    }
}
