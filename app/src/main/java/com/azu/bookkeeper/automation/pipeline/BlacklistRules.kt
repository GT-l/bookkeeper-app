package com.azu.bookkeeper.automation.pipeline

/**
 * 全局页面黑名单（v1.4.0）。
 *
 * 黑名单优先级**高于所有 PageSignature**——命中任一禁止条件立即 REJECT，
 * 不记录 unknown_pages，不启动 OCR，不启动 Parser。
 *
 * 设计原则：
 * - 付款前的所有中间态一律禁止（密码/指纹/人脸/付款码/收款码/确认付款页）；
 * - 列表页一律禁止（账单列表/订单列表/交易记录/零钱明细）——列表页里的单条
 *   订单可能有正确字段，但"列表页"本身不是单笔交易的最终凭证，容易误判；
 * - 聊天/社交场景一律禁止（聊天转账卡片/红包卡片/朋友圈/公众号图文）——
 *   这些是触发源，不是交易凭证页；
 * - 商品详情/未完成订单/退款申请一律禁止——订单创建不等于支付成功。
 *
 * 现有黑名单组件保持不动：ForegroundShadeGuard / WechatNonPaymentPageGuard /
 * OcrPageMask 继续在识屏主入口工作。这里是 Pipeline Gate 3 的一个**前置硬闸**，
 * 不替代旧组件——双重保护。
 */
object BlacklistRules {

    /**
     * 黑名单关键词（compact = text.replace("\n","").replace(" ","")）。
     * 命中任一 = REJECT。
     */
    private val FORBIDDEN_KEYWORDS = listOf(
        // 付款前中间态
        "确认付款", "请输入支付密码", "请输入密码", "请验证指纹", "请验证人脸",
        "指纹验证", "人脸验证", "选择支付方式", "选择银行卡", "银行卡选择",
        "待支付", "付款前确认", "提交订单", "立即下单", "去支付", "确认订单",
        "立即预订",

        // 付款码 / 收款码（二维码扫描界面，不是交易凭证）
        "付款码", "收款码", "向商家付款",

        // 列表页（不是单笔交易最终凭证）
        "账单列表", "交易记录", "零钱明细", "余额明细", "订单列表",
        "未完成订单", "我的订单", "全部订单",

        // 聊天/社交（触发源，不是凭证页）
        "转账卡片", "红包卡片", "发起群收款", "聊天", "公众号图文", "朋友圈",

        // 其他
        "商品详情", "退款申请", "密码输入", "钱包首页", "零钱余额"
    )

    /**
     * 检查页面是否命中黑名单。
     * @return null = 通过；否则返回命中的关键词（便于 unknown_pages.rejection_reason）
     */
    fun check(text: String): String? {
        if (text.isBlank()) return null
        val compact = text.replace("\n", "").replace(" ", "")
        return FORBIDDEN_KEYWORDS.firstOrNull { compact.contains(it) }
    }
}
