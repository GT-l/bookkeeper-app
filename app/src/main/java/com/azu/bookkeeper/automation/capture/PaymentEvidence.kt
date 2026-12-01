package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.core.SafeRegex

/**
 * D 组公共支付证据常量（独立 object，只读适配，不改动任何冻结文件）。
 *
 * 为什么需要这一层：冻结对象 [ForegroundShadeGuard] / [WechatNonPaymentPageGuard] /
 * [PaymentScreenRecognizer] 各自维护了一份「单笔交易凭据」，但它们的 PAY_EVIDENCE 都是
 * **private**，外部无法直接引用；而 D1 状态机与 D3 判定都需要同一套凭据口径。
 * 这里做只读适配——把两份 private 列表**逐字复制**成一份只读联合列表，并注明来源，
 * 而不是去修改冻结对象或反射访问 private 成员。
 *
 * 安全边界（与记账铁律一致）：
 * - 本对象只回答「这一屏有没有支付凭据 / 命中了哪几类凭据」，**不产生新候选、不猜金额、
 *   不自动记账**。单证据绝不自动记账，是否提交由 D3 结合状态机证据与更多条件决定。
 * - 广告页的「限时秒杀 / 立即支付」是 [PaymentScreenRecognizer] 的 ENTRY 文案，
 *   不是支付凭据；本对象不会把它们算进 [hasEvidence]。
 * - 正则一律走 [SafeRegex.of]，禁止直接构造 Regex()：Android ICU 在类初始化期编译
 *   失败会把整个类变成 ExceptionInInitializerError（见 SafeRegex 注释）。
 */
object PaymentEvidence {

    /** 类别名常量，供 D3 直接比较，避免各处硬编码字符串。 */
    const val KIND_SUCCESS_WORD = "SUCCESS_WORD"
    const val KIND_ORDER_ID = "ORDER_ID"
    const val KIND_AMOUNT = "AMOUNT"
    const val KIND_MERCHANT_LABEL = "MERCHANT_LABEL"

    /**
     * 公共支付凭据（只读联合列表）。
     *
     * 来源一：[ForegroundShadeGuard] 的 private PAY_EVIDENCE（13 项），逐字复制：
     * 支付成功 / 付款成功 / 交易成功 / 交易完成 / 当前状态 / 支付时间 / 交易单号 /
     * 订单号 / 商户全称 / 商品说明 / 实付 / 付款方式 / 支付方式。
     * 来源二：[WechatNonPaymentPageGuard] 的 private PAY_EVIDENCE（新增 8 项），逐字复制：
     * 商户单号 / 支付凭证 / 账单详情 / 交易详情 / 转账详情 / 红包详情 / 金额： / 收款方。
     *
     * 两个来源重叠的项已去重；冻结对象本身未改动。
     */
    val PAY_EVIDENCE: List<String> = listOf(
        // —— 来自 ForegroundShadeGuard.PAY_EVIDENCE（private，只读复制）——
        "支付成功", "付款成功", "交易成功", "交易完成", "当前状态", "支付时间",
        "交易单号", "订单号", "商户全称", "商品说明", "实付", "付款方式", "支付方式",
        // —— 来自 WechatNonPaymentPageGuard.PAY_EVIDENCE（private，只读复制）——
        "商户单号", "支付凭证", "账单详情", "交易详情", "转账详情", "红包详情",
        "金额：", "收款方",
        // —— v1.3.37：微信转账 / 收款 / 红包完成态（与冻结词表 WECHAT_SUCCESS 同源，只读复制）——
        // 微信收付款结果页（尤其自绘 / WebView 的转账·收款页）常常只写「转账成功 / 已收钱 /
        // 已存入零钱」+ 金额，既没有「账单详情」也没有「交易单号」。旧 PAY_EVIDENCE 一条都不命中，
        // D2 状态机永远算不出凭据 → 停在 IDLE → 整个页面不识别（用户反馈「无法识别转账和收款」）。
        "转账成功", "已转账", "转账已发出", "已存入对方零钱", "对方已收款",
        "已收钱", "已收款", "收款成功", "收款到账", "已存入零钱",
        "已存入你的零钱", "已存入余额", "红包已领取", "红包已发送", "已发送红包"
    )

    /**
     * 完成态词：只用于 [evidenceKinds] 的 SUCCESS_WORD 分类。
     *
     * 注意与冻结词表的关系：这里**没有修改** [PaymentScreenRecognizer] 的 SUCCESS /
     * ENTRY / DETAIL 词表，只是一份独立的、更窄的凭据分类用词。宁可漏记不可错记，
     * 因此「立即支付 / 待支付 / 收银台」这类 ENTRY 词绝不在其中。
     */
    private val SUCCESS_WORDS = listOf(
        "支付成功", "付款成功", "交易成功", "交易完成", "转账成功",
        "已支付", "支付完成", "扣款成功", "支付已完成", "付款完成",
        "已付款", "支付完毕", "成功支付", "收款成功",
        // v1.3.37：微信转账 / 收款完成态（与冻结 WECHAT_SUCCESS / TRANSFER_IN_HINTS 同源）。
        // 「已收钱 / 已存入零钱」这类收账页文案也是明确完成态，不能只算金额一类证据。
        "已收钱", "已收款", "已存入零钱", "已存入对方零钱", "已存入你的零钱",
        "已存入余额", "对方已收款", "收款到账", "红包已领取", "转账已发出", "已转账",
        // v1.3.40：消费 App（美团/饿了么/滴滴/高德/携程/肯德基）订单详情页完成态。
        // 这些词不会出现在支付 App（微信/支付宝）成功页上——后者只写「已支付/支付成功」。
        // 加在这里的目的：让 evidenceKinds(text) 能在 `hasEvidence` 级别识别消费 App 订单详情页，
        // 而不是等 PaymentScreenRecognizer.classify() 落到最后的 ConsAppOrderRecognizer fallback。
        "已完成", "已服务", "已送达", "待评价",
        "已核销", "已消费", "已出行", "已乘车",
        "已入住", "已退房", "已出票", "已改签",
        "已取餐", "已制作完成"
    )

    /** 订单号标签：必须有「标签 + 数字」才算 ORDER_ID，裸标题「订单」不算。 */
    private val ORDER_ID_LABELS = listOf(
        "交易单号", "商户单号", "订单编号", "订单号", "交易编号", "转账单号", "单号"
    )

    /** 商户标签：只认明确标签，不猜第一行文字（收单机构等不能当商户）。 */
    private val MERCHANT_LABELS = listOf(
        "商户全称", "商户简称", "商户名称", "商户", "商家",
        "收款方", "收款人", "交易对方", "付款给", "付款至"
    )

    /** 带货币符号或「元」单位的金额 token。空白集合显式列出，不在字符类里用 \s。 */
    private val AMOUNT_TOKEN = SafeRegex.of(
        """(?:[¥￥][ \t\u00a0\u3000]*[0-9][0-9,]*(?:\.[0-9]+)?|[0-9][0-9,]*(?:\.[0-9]+)?[ \t\u00a0\u3000]*元)"""
    )

    /** 「实付 / 金额」等带标签的金额 token。 */
    private val AMOUNT_LABEL_TOKEN = SafeRegex.of(
        """(?:实付|实付款|支付金额|付款金额|订单金额|交易金额|金额)[:：]?[ \t\u00a0\u3000]*[0-9]"""
    )

    /**
     * 订单号 token：标签后 16 个字符内出现数字才算命中。
     * 用 [^\r\n] 而不是 . ，避免「订单号」和值被换行拆开后误跨行匹配。
     */
    private val ORDER_ID_TOKEN = SafeRegex.of(
        """(?:交易单号|商户单号|订单编号|订单号|交易编号|转账单号|单号)[^\r\n]{0,16}[0-9]"""
    )

    /** 文本是否含任一支付凭据（两个冻结对象的 private 凭据集合的只读联合口径）。 */
    fun hasEvidence(text: String): Boolean =
        text.isNotBlank() && PAY_EVIDENCE.any { text.contains(it) }

    /**
     * 命中的凭据类别集合，供 D3 组合判定。
     *
     * 返回值只是「出现了什么」，不构成支付成功结论：ORDER_ID + AMOUNT 不等于成功，
     * 仍需 SUCCESS_WORD 或 D1 的两帧证据，且由 D3 按更严格规则决定是否记账。
     */
    fun evidenceKinds(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        val kinds = linkedSetOf<String>()
        if (SUCCESS_WORDS.any { text.contains(it) }) kinds += KIND_SUCCESS_WORD
        if (ORDER_ID_LABELS.any { text.contains(it) } && ORDER_ID_TOKEN.containsMatchIn(text)) {
            kinds += KIND_ORDER_ID
        }
        if (AMOUNT_TOKEN.containsMatchIn(text) || AMOUNT_LABEL_TOKEN.containsMatchIn(text)) {
            kinds += KIND_AMOUNT
        }
        if (MERCHANT_LABELS.any { text.contains(it) }) kinds += KIND_MERCHANT_LABEL
        return kinds
    }
}
