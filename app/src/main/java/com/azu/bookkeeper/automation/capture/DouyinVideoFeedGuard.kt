package com.azu.bookkeeper.automation.capture

/**
 * v1.5.4：抖音「视频流页面」门禁（真机问题：刷视频刷到别人晒的订单截图，被自动记一笔）。
 *
 * 为什么单独做一个门禁，而不是改冻结的 [PaymentScreenRecognizer]：
 * - 视频里出现的订单截图确实带「实付 / 订单号 / 支付成功」这类凭据，冻结词表会判成 SUCCESS；
 * - 用户是在**看视频**，不是在自己付款——结构性判据（推荐 / 关注 / 同城 tab、点赞评论转发、
 *   视频播放器控件）必须优先于页面里的文本凭据；
 * - 与 [WechatNonPaymentPageGuard] 同一套路：只做否定、不产生新候选，命中后整轮跳过。
 *
 * 安全边界：抖音**订单详情页**是独立页面，带「订单详情 / 实付 / 订单号 / 收货地址」等单笔凭据，
 * 且**不带推荐流 tab / 点赞评论控件**，因此不会被本门禁误伤。
 * 反过来：视频画面里别人的订单截图也会带「实付 / 订单号」，所以强结构性视频判据**优先于文本凭据**——
 * 这正是用户报的 bug（刷视频时别人订单被自动记账），不能让凭据把结构判据翻掉。
 *
 * 不联网、不读库、无 Android 依赖，可 JVM 单测。冻结文件 SHA 未改。
 */
object DouyinVideoFeedGuard {

    data class Decision(val skip: Boolean, val reason: String)

    /** 抖音推荐流的顶部 tab。命中 2 个即可确定是视频入口页。 */
    private val FEED_TABS = listOf("推荐", "关注", "同城", "朋友")

    /** 底部主 tab（我的 / 首页 / 消息），命中 2 个可佐证在主壳层。 */
    private val SHELL_TABS = listOf("首页", "消息", "我", "朋友")

    /** 视频流专属的交互控件文案——这些词不会出现在单笔订单详情页。 */
    private val VIDEO_CONTROLS = listOf(
        "点赞", "评论", "收藏", "转发", "分享", "不感兴趣", "进入直播间",
        "长按加速", "双击点赞", "上下滑动", "全屏", "倍速", "弹幕", "作品", "粉丝"
    )

    /** 单笔交易凭据：出现任意一个就说明快照里确有自己的一笔订单，不能当视频流跳过。 */
    private val ORDER_EVIDENCE = listOf(
        "订单详情", "实付", "支付成功", "付款成功", "交易成功", "交易单号", "商户单号",
        "支付时间", "订单号", "收款方", "账单详情", "待付款", "待收货", "待评价",
        "申请退款", "售后服务", "查看物流", "确认收货", "立即付款", "再次购买"
    )

    fun hasOrderEvidence(text: String): Boolean =
        text.isNotBlank() && ORDER_EVIDENCE.any { text.contains(it) }

    /**
     * 判定入口。skip=true 表示这一屏是视频流，调用方应整轮跳过：
     * 不识别、不有界重读、不截图 OCR、不提交、不自动记账。
     *
     * 只看包名 + 文本结构，不接收 className：截图 OCR / 主动识屏链路的类名可能来自旧窗口。
     */
    fun evaluate(packageName: String, text: String): Decision {
        if (PaymentScreenRecognizer.normalizePackage(packageName) != PaymentScreenRecognizer.DOUYIN) {
            return Decision(false, "")
        }
        if (text.isBlank()) return Decision(false, "")

        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val compact = lines.joinToString("")

        // 结构性判据优先于文本凭据（与 WechatNonPaymentPageGuard 的聊天输入框同口径）：
        // 1) 顶部推荐流 tab（推荐 / 关注 / 同城 / 朋友）命中 2 个 → 视频入口页
        val feedTabs = FEED_TABS.count { tab -> lines.any { isTabLine(it, tab) } }
        val controls = VIDEO_CONTROLS.count { compact.contains(it) }
        if (feedTabs >= 2) return Decision(true, "feedTabs:$feedTabs+controls:$controls")

        // 2) 视频页即使 tab 被裁掉，点赞/评论/转发/不感兴趣等控件会成组出现
        if (controls >= 3) return Decision(true, "videoControls:$controls")

        // 3) 主壳层：底部 tab + 视频控件同时出现
        val shellTabs = SHELL_TABS.count { tab -> lines.any { it == tab } }
        if (shellTabs >= 2 && controls >= 1) return Decision(true, "shell:$shellTabs+controls:$controls")

        // 4) 弱信号：只有「视频控件 + 无单笔订单凭据」才跳过；有真实订单凭据时放行。
        //    这一档兜住 tab 没读出、只读到控件文案的情况。
        if (!hasOrderEvidence(text) && controls >= 1 && feedTabs >= 1) {
            return Decision(true, "weakFeed:$feedTabs+controls:$controls")
        }

        return Decision(false, "")
    }

    /** 便捷判定：供自动识屏 / 主动识屏 / 通知栏三条链路在提交前统一调用。 */
    fun shouldSkip(packageName: String, text: String): Boolean = evaluate(packageName, text).skip

    /** 独立 tab 行，允许「推荐12」这种未读角标，但「推荐关注」不算单个 tab。 */
    private fun isTabLine(value: String, token: String): Boolean {
        if (value == token) return true
        if (!value.startsWith(token)) return false
        val rest = value.substring(token.length).trim()
        return rest.isNotEmpty() && rest.all { it.isDigit() }
    }
}
