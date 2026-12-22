package com.azu.bookkeeper.automation.classify

/**
 * v1.6.2：按页面文字粗归类的共享词表（纯函数，无 Android 依赖）。
 *
 * 背景：自动识屏（CaptureCoordinator）以前只认数据库里 categoryId>0 的分类规则，
 * 种子规则里的通用商家词（滴滴 / 高德 / 美团…）categoryId 全是 0，不会参与分类，
 * 结果打车订单直接落进默认分类「其他支出」；而手动识屏（AutoRecordUseCase）另有一套
 * 关键词表却没和自动链路共享。
 *
 * 现在两处共用同一份词表：先匹配商户 / 用途 / 原文，再对应用户现有分类名。
 * 只做粗粒度建议（用户事后仍可改），命中不了返回 null 交给默认分类兜底。
 */
object CategoryKeywordGuesser {

    data class Guess(val categoryKeyword: String, val matchedHint: String)

    private val CATERING = listOf(
        "餐", "饭", "食", "咖啡", "奶茶", "茶", "火锅", "烧烤", "面", "粉", "饺",
        "肯德基", "麦当劳", "星巴克", "瑞幸", "蜜雪", "喜茶", "奈雪", "汉堡", "寿司",
        "烘焙", "小吃", "外卖", "饿了么", "美团外卖"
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
    private val MEDICAL = listOf("药", "医院", "诊所", "体检", "口腔", "眼科")
    private val LIVING = listOf("话费", "宽带", "流量", "电费", "水费", "燃气", "物业", "快递")

    private val GROUPS: List<Pair<String, List<String>>> = listOf(
        "餐饮" to CATERING,
        "购物" to SHOPPING,
        "交通" to TRANSPORT,
        "娱乐" to FUN,
        "医疗" to MEDICAL,
        "生活" to LIVING
    )

    /** 返回建议的分类名关键词（与默认分类名同口径）与命中的线索词。 */
    fun guess(text: String): Guess? {
        if (text.isBlank()) return null
        for ((category, hints) in GROUPS) {
            val hit = hints.firstOrNull { text.contains(it, ignoreCase = true) }
            if (hit != null) return Guess(category, hit)
        }
        return null
    }

    /** 在用户现有分类里按名字粗匹配（复用两类链路原有口径）。 */
    fun matchCategoryId(
        text: String,
        categories: List<Pair<Long, String>>
    ): Long? {
        val guess = guess(text) ?: return null
        return categories.firstOrNull { it.second.contains(guess.categoryKeyword) }?.first
    }
}
