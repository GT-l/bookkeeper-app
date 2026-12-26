package com.azu.bookkeeper.automation.capture

/** 首页卡片会展示完整的付款文案。优先看导航和入口结构，不让卡片中的金额触发读屏。 */
object AlipayHomeGuard {
    private val tabs = listOf("首页", "理财", "口碑", "生活", "视频", "消息", "我的")
    private val tools = listOf("扫一扫", "收付款", "出行", "卡包", "碰一下", "小程序", "蚂蚁森林")
    private val summaries = listOf("消息盒子", "消息中心", "消息提醒", "消息通知", "最新消息", "消息摘要",
        "消息简报", "消息简略", "服务消息", "查看更多消息", "查看全部消息")
    private val tab = Regex("""^(首页|理财|口碑|生活|视频|消息|我的)(?:[0-9]+[+]?|[ ,，、]*(?:已选中|选中|标签|按钮|未读).*)?$""")
    fun matches(pkg: String, text: String): Boolean {
        if (PaymentScreenRecognizer.normalizePackage(pkg) != PaymentScreenRecognizer.ALIPAY) return false
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val nav = lines.mapNotNull { tab.matchEntire(it)?.groupValues?.get(1) }.toSet()
        val compact = lines.joinToString("").filterNot(Char::isWhitespace)
        val entries = tools.count { it in compact }
        if ("首页" in nav && nav.size >= 3 || entries >= 3 && ("扫一扫" in compact || "首页" in compact)) return true
        if (tabs.count { it in compact } >= 4 && "首页" in compact && "我的" in compact) return true
        val summary = summaries.any { it in compact }
        if (summary && (entries >= 1 || "首页" in nav || "消息" in nav)) return true
        val detail = listOf("账单详情", "交易详情", "订单详情", "交易号", "订单号", "订单编号", "付款时间", "支付时间")
            .any { it in compact }
        return !detail && (summary || entries >= 2 && ("消息" in compact || "首页" in compact))
    }
}
