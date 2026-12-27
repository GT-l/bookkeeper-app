package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.ocr.OcrTextNormalizer

/**
 * 退款页面否定门禁（修复「退款被识屏记成新收入」）。
 *
 * 为什么需要：
 * 冻结文件 [PaymentScreenRecognizer] 用「已到账 / 已存入零钱 / 收款到账」判收入方向，
 * 而微信、支付宝的退款到账页恰好也有这些词；其 transferHit() 又不检查「已退款」这类
 * 否定词（NEGATIVE 只用于降置信度，不参与方向）。结果是退款成功页被判成 INCOME，
 * 经 CaptureCoordinator 落成一笔全新的收入账单——既与真实收支不符，也和项目已有的
 * 「资金往来 → 退款管理」正规入口重复。
 *
 * 冻结文件 SHA 被静态脚本钉住，不能改词表。因此本对象只做否定：在方向转换为
 * BillType 的唯一汇流点（CaptureCoordinator）以及摇一摇、通知栏、微信兜底支路加闸门。
 * 命中退款页一律不自动记账，把登记权交回用户；符合「宁可漏记不可错记」。
 *
 * v1.4.7 补漏（用户再次反馈「部分退款仍被记成收入」）：
 * 1. 强退款词**优先于**收款 UI 放行词——旧实现的 COLLECT_UI_HINTS 绝对放行会让
 *    「商户收款 + 退款成功」整页逃过门禁（退款详情页常带原收款 UI 词）；
 * 2. 增加「裸退款 + 收入词共现」判定——覆盖「退款 ¥100」+「已到账」这种节点拆行、
 *    没有「退款成功」复合词的页面；只在这些页面才拦，不会误伤「七天无理由退款」；
 * 3. 统一走 [OcrTextNormalizer]（繁体/形近字）并剔除全角空格 U+3000、NBSP U+00A0，
 *    与冻结文件 classify 的 compact 口径对齐。
 *
 * 判定只用页面文本，不针对某个商户做特调；字符串 contains，不用正则（无 ICU 兼容风险）。
 */
object RefundPageGuard {

    /**
     * 退款完成态 / 中间态强凭据。命中即拦，优先级高于收款 UI 结构词。
     *
     * v1.7.9：移除按钮文案「申请退款」——已完成订单详情页底部固定挂「申请退款」入口
     * （拼多多、淘宝、1688 实测），它不是退款流程本身。真正的退款申请页 / 退款详情页
     * 一定还带「退款金额 / 退款原因 / 退款方式 / 退款进度」等表单字段（见下方组合判定）。
     */
    private val STRONG_REFUND_HINTS = listOf(
        "退款成功", "退款到账", "退款已到账", "已到账的退款", "退款入账", "退款受理",
        "已退款", "已经退款", "已原路退回", "原路退回", "原路退还", "已退回", "已退还", "已返还",
        "退回零钱", "退回余额", "退回原账户", "退款完成", "退款金额",
        "退款中", "退款处理中", "待退款", "退款待处理",
        "退款已发起", "退款通知", "退款失败", "退款关闭", "发起退款",
        "退款进度", "退款原因", "退款申请已提交"
    )

    /** 退款入口按钮文案：单独出现不拦，必须与退款表单字段共现才拦。 */
    private val REFUND_ACTION_HINTS = listOf("申请退款", "退款申请")

    /** 退款表单 / 流程页才有的结构字段（底部单个按钮不会带这些词）。 */
    private val REFUND_FORM_CONTEXT = listOf(
        "退款金额", "退款原因", "申请退款原因", "退款方式", "退款账户", "退款路径",
        "退款进度", "退款申请已提交", "选择退款", "退款类型"
    )

    /**
     * 收入方向凭据：与裸「退款」共现时判为退款页。
     * 这些词都来自冻结词表的收入词集合，退款到账页会同时出现它们。
     */
    private val INCOME_HINTS = listOf(
        "已到账", "已存入零钱", "已存入余额", "收款成功", "已收款", "已收钱",
        "收款到账", "到账通知", "入账金额", "收到一笔", "已入账", "到账"
    )

    /**
     * 页面里的「退款」若只是说明性文案（退货政策、用户须知），不算退款页。
     * 共现判定时先把这些短语剔除，再检查是否仍有裸「退款」。
     */
    private val REFUND_MENTION_EXCLUSIONS = listOf(
        "无理由退款", "支持退款", "退款规则", "退款政策", "退款说明",
        "退款须知", "可在支持的商户扫码退款", "退款服务", "退款流程", "退款说明"
    )

    /** 页面是否是退款相关页面，不应作为新交易自动入账。 */
    fun isRefundPage(text: String): Boolean {
        if (text.isBlank()) return false
        val compact = compact(OcrTextNormalizer.normalize(text))
        if (compact.isBlank()) return false
        // ① 强退款完成态 / 中间态：命中即拦，不再为任何收款 UI 词让路
        if (STRONG_REFUND_HINTS.any { compact.contains(it) }) return true
        // ①-b 退款入口词 + 退款表单字段共现才拦：订单详情底部单独的「申请退款」按钮不拦
        if (REFUND_ACTION_HINTS.any { compact.contains(it) } &&
            REFUND_FORM_CONTEXT.any { compact.contains(it) }
        ) return true
        // ② 裸「退款」+ 收入词共现：覆盖「退款 ¥100 / 已到账」这类没有复合词的页面。
        //    先剔除说明性短语，避免误伤「七天无理由退款」「支持退款」的普通收款页。
        var mention = compact
        for (phrase in REFUND_MENTION_EXCLUSIONS) {
            if (phrase in mention) mention = mention.replace(phrase, "")
        }
        if (mention.contains("退款") && INCOME_HINTS.any { compact.contains(it) }) return true
        return false
    }

    /** 去空白后匹配：节点读屏常把「退款 成功」拆成两行，全角空格 / NBSP 也要吞掉。 */
    private fun compact(text: String): String = buildString {
        text.forEach { ch ->
            if (!ch.isWhitespace() && ch != '\u3000' && ch != '\u00A0') append(ch)
        }
    }

    /** 语义别名：供方向判定处调用，读起来更贴合调用点。 */
    fun shouldSkipAutoRecord(text: String): Boolean = isRefundPage(text)

    /**
     * v1.4.8：方向兜底（C-05）。
     *
     * 冻结文件 [PaymentScreenRecognizer] 的 `directionOf` 只检查转出/转入词，
     * **不检查**「已退款 / 支付失败 / 已取消」，退款到账页仍可能被判成 INCOME。
     * 这里在方向 → BillType 的唯一汇流点返回 NEUTRAL，让调用方作废方向、不自动记账。
     * 返回 null 表示不是退款页，调用方继续用原方向。
     */
    fun directionOverride(text: String): BillDirection? =
        if (isRefundPage(text)) BillDirection.NEUTRAL else null
}
