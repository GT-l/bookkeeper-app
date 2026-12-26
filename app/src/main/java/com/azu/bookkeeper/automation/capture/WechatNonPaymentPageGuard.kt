package com.azu.bookkeeper.automation.capture

/**
 * v1.3.33：微信「非交易现场」门禁（真机问题：聊天列表出现支付 / 银行字眼就自动记一笔）。
 *
 * 为什么需要它：冻结的 [PaymentScreenRecognizer] 用「聊天页类名」+「按住说话 / 发消息」
 * 两道判据挡聊天气泡，但主动扫描读到的 `root.className` 常常只是 FrameLayout / View，
 * 会话列表页又没有输入框提示 —— 两道判据同时失效。这时只要列表里有一条转账消息预览
 * （「对方已收款」「转账成功」），转账词表就会把整页判成 SUCCESS 并提交，
 * 而这一屏实际只有会话条目和用户信息，没有任何账单字段。
 *
 * 修法：新增一个**只做否定、不产生新候选**的纯函数门禁，用页面结构而不是消息正文判定
 * 「这不是交易现场」。命中后整轮跳过：不识别、不有界重读、不截图 OCR、不提交。
 *
 * 判据全部是结构性的，不针对某个商户 / 某个文案做特调：
 * 1. 微信底部主 tab（微信 / 通讯录 / 发现 / 我）命中 3 个 → 主界面、我页、通讯录页；
 * 2. 个人资料字段 + 功能入口，且没有单笔凭据 → 「我 / 服务 / 联系人资料」页；
 * 3. 通讯录二级入口（新的朋友 / 群聊 / 标签 / 公众号）≥2 → 通讯录页；
 * 4. 搜索入口 / 公众号会话行 + 多个时间标记 → 会话列表页；
 * 5. 聊天气泡结构提示 → 聊天详情页（冻结词表靠类名才挡得住时的兜底）。
 *
 * 安全边界：出现任一单笔交易凭据（支付成功 / 交易单号 / 商户全称 / 实付 / 账单详情…）
 * 时除主 tab 外一律不跳过。真实支付结果页是独立全屏 Activity，不会带微信底部 tab。
 * 冻结文件 SHA 未变；本对象不修改任何既有词表与状态机。
 */
object WechatNonPaymentPageGuard {

    data class Decision(val skip: Boolean, val reason: String)

    /** 微信底部主 tab，命中 3 个即可确定是主界面壳层（支付页不会带这些）。 */
    private val HOME_TABS = listOf("微信", "通讯录", "发现", "我")

    /** 「我 / 服务 / 钱包」页的功能入口。 */
    private val PROFILE_ENTRIES = listOf(
        "服务", "支付", "钱包", "卡包", "零钱", "收藏", "朋友圈", "设置"
    )

    /** 个人信息字段：出现这些说明这一屏在展示用户资料，而不是一笔交易。 */
    private val PROFILE_FIELDS = listOf(
        "微信号", "昵称", "设置备注和标签", "个人资料", "头像", "地区"
    )

    /** 通讯录二级入口。 */
    private val CONTACT_ENTRIES = listOf("新的朋友", "群聊", "标签", "公众号", "联系人")

    /** 会话列表里的时间标记。 */
    private val RECENT_MARKERS = listOf("昨天", "前天", "星期", "刚刚")

    /** 聊天详情页结构提示（不是消息正文）。 */
    private val CHAT_HINTS = listOf("按住说话", "发消息", "输入消息", "语音通话", "表情按钮")

    /**
     * 单笔交易凭据：出现任意一个就说明快照里确实有支付页内容，
     * 不能再按「用户信息页」来跳过，否则会把真账单吞掉。
     */
    private val PAY_EVIDENCE = listOf(
        "支付成功", "付款成功", "交易成功", "交易完成", "当前状态", "支付时间",
        "交易单号", "商户单号", "订单号", "商户全称", "商品说明", "实付",
        "支付凭证", "账单详情", "交易详情", "转账详情", "红包详情",
        "付款方式", "支付方式", "金额：", "收款方",
        // v1.4.1：必须与 PaymentEvidence.PAY_EVIDENCE 同步。
        // 旧表只有「支付成功」系词，微信转账结果页写的是「转账成功 / 对方已收款」，
        // evidence=false 后，若页面同时带「零钱」「服务」「我」等结构词，会被本门禁
        // 判成 profile / 会话列表而整轮跳过 —— 真机表现为「转账页突然不识别」。
        "转账成功", "转账已发出", "已存入对方零钱", "收款成功", "收款到账",
        "已存入零钱", "转账金额"
        // 刻意不收「对方已收款 / 已收钱 / 已转账 / 已收款」：这些是聊天消息预览的高频词，
        // 收进来会让会话列表重新被误判成支付现场（v1.3.33 的老 bug 回归）。
        // 转账/收款结果页另有「转账成功 / 收款成功 / 已存入零钱」等强凭据，足够放行。
    )

    fun hasPaymentEvidence(text: String): Boolean =
        text.isNotBlank() && PAY_EVIDENCE.any { text.contains(it) }

    /**
     * 判定入口。skip=true 表示这一屏没有账单信息，调用方应整轮跳过。
     * 只看包名与文本结构，不接收 className：截图 OCR 链路的类名可能来自旧窗口。
     */
    fun evaluate(packageName: String, text: String): Decision {
        if (PaymentScreenRecognizer.normalizePackage(packageName) != PaymentScreenRecognizer.WECHAT) {
            return Decision(false, "")
        }
        if (text.isBlank()) return Decision(false, "")

        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val compact = lines.joinToString("")

        // 1) 底部主 tab：主界面 / 我 / 通讯录 / 发现都常驻，四个里命中三个即可确定
        val tabs = HOME_TABS.count { tab -> lines.any { isStandaloneTab(it, tab) } }
        if (tabs >= 3) return Decision(true, "homeTabs:$tabs")

        val evidence = hasPaymentEvidence(text) || WechatReceipt.isPaidFee(text)

        // 2) 「我 / 服务 / 联系人资料」页：只有用户信息 + 功能入口，没有单笔凭据
        val profileFields = PROFILE_FIELDS.count { compact.contains(it) }
        val profileEntries = PROFILE_ENTRIES.count { compact.contains(it) }
        if (!evidence && profileFields >= 1 && profileEntries >= 2) {
            return Decision(true, "profile:$profileFields+$profileEntries")
        }

        // 3) 通讯录页
        val contactEntries = CONTACT_ENTRIES.count { compact.contains(it) }
        if (!evidence && contactEntries >= 2) {
            return Decision(true, "contacts:$contactEntries")
        }

        // 4) 会话列表：搜索入口 / 公众号会话行 + 多个时间标记。
        //    消息预览里的「对方已收款」是聊天内容，不能当页面状态。
        val searchEntry = lines.any { it == "搜索" || (it.startsWith("搜索") && it.length <= 8) }
        val listRows = lines.count { line ->
            (line.contains("微信支付") || line.contains("银行")) && line.length in 2..24
        }
        val recentCount = RECENT_MARKERS.count { compact.contains(it) } +
            lines.count { isClockLine(it) }
        if (!evidence && (searchEntry || listRows >= 1) && recentCount >= 1) {
            return Decision(true, "conversationList:$recentCount")
        }

        // 5) 聊天详情页结构提示（冻结词表在 className 缺失时挡不住的兜底）
        //    v1.4.1：这里刻意不看 evidence。聊天消息预览里也会出现「转账成功」，
        //    而真实支付结果页绝不可能是「按住说话 / 发消息」的输入框结构。
        //    结构性判据优先于文本凭据，否则补了转账词会把聊天详情重新误记成账单。
        if (CHAT_HINTS.any { compact.contains(it) }) {
            return Decision(true, "chatUi")
        }

        return Decision(false, "")
    }

    /** 便捷判定：供三条链路在提交 / OCR 前统一调用。 */
    fun shouldSkip(packageName: String, text: String): Boolean = evaluate(packageName, text).skip

    /** 独立 tab 行，允许「微信3」这种未读角标，但「微信支付」绝不能算「微信」tab。 */
    private fun isStandaloneTab(value: String, token: String): Boolean {
        if (value == token) return true
        if (!value.startsWith(token)) return false
        val rest = value.substring(token.length).trim()
        return rest.isNotEmpty() && rest.all { it.isDigit() }
    }

    /** 独立的时间行：H:mm / HH:mm，纯字符判断不用正则。 */
    private fun isClockLine(value: String): Boolean {
        if (value.length !in 4..5) return false
        val idx = value.indexOf(':')
        if (idx <= 0 || idx != value.length - 3) return false
        return value.substring(0, idx).all { it.isDigit() } &&
            value.substring(idx + 1).all { it.isDigit() }
    }
}
