package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.dedup.MoneyKey

/**
 * D3：双证据闸门（独立 object，纯函数，无 Android 依赖）。
 *
 * 记账铁律：宁可漏记不可错记；单证据绝不自动记账；不猜金额。
 * 本对象只回答「这一屏同时出现了几类独立证据」，不产生新候选、不补金额、不提交记账。
 *
 * 四类证据彼此独立，同一类出现多个关键词也只算一类（kinds 是 Set）：
 * ① 成功词；② 严格单号；③ 语义金额（MoneyKey 能归一到「分」才算）；④ 商户标签行。
 * ≥2 类 → ALLOW_AUTO（仍只是「允许自动」，不等于已支付）；
 * ==1 类 → NEEDS_CONFIRM；==0 → DISCARD。
 *
 * 只引用冻结对象的只读查询接口（PaymentEvidence / StrictOrderId / MoneyKey），
 * 绝不修改任何冻结对象或其词表；不使用 Regex()，无需正则。
 */
object DoubleEvidenceGate {

    enum class Decision { ALLOW_AUTO, NEEDS_CONFIRM, DISCARD }

    /**
     * @param kinds 命中的证据类别（PaymentEvidence.KIND_* 常量），去重后的 Set。
     * @param keywords 只记录命中的**关键词字符串**，不记录完整屏幕文本（避免整屏原文外泄）。
     */
    data class Verdict(
        val decision: Decision,
        val kinds: Set<String>,
        val keywords: List<String>
    )

    /**
     * 成功词口径（重要，按约束注明）：
     * [WechatPayFinalPageResolver] 的 FINAL_HINTS 是 **private**，无法直接引用；
     * 因此成功词判定改用 [PaymentEvidence.evidenceKinds] 的 SUCCESS_WORD 分类做近似。
     * 这里刻意**不**用 [PaymentEvidence.hasEvidence]：后者的 PAY_EVIDENCE 还包含订单号、
     * 金额、商户标签，拿它当成功词会把「商户全称 + ¥x」错算成「成功词 + 金额」两类而放行。
     *
     * 下面这份只读词表与 PaymentEvidence.SUCCESS_WORDS 同源，只用于 keywords 留痕，
     * 不参与决策，也不会新增任何成功词。
     */
    private val SUCCESS_HINTS = listOf(
        "支付成功", "付款成功", "交易成功", "交易完成", "转账成功",
        "已支付", "支付完成", "扣款成功", "支付已完成", "付款完成",
        "已付款", "支付完毕", "成功支付", "收款成功"
    )

    /**
     * 商户标签行：只认明确标签，不猜第一行文字（与 PaymentEvidence.MERCHANT_LABELS 同源）。
     * [com.azu.bookkeeper.automation.ocr.UiChromeText] 没有公开的商户标签查询接口
     * （SINGLE_BILL_MARKERS 为 private），因此采用等价的显式标签清单判定。
     */
    private val MERCHANT_LABELS = listOf(
        "商户全称", "商户简称", "商户名称", "商户：", "商户:", "商家",
        "收款方", "收款人", "交易对方", "付款给", "付款至", "商户"
    )

    /**
     * 统计文本中互相独立的证据类别并给出裁决。
     *
     * @param packageName 预留给调用方透传（如 looksLikeReceipt 兜底路径）；
     *                    证据判定本身只用文本，不因包名放宽或收紧，
     *                    支付包白名单由 D8 [NotificationArmingGuard] 单独负责。
     */
    fun evaluate(text: String, packageName: String = ""): Verdict {
        if (text.isBlank()) return Verdict(Decision.DISCARD, emptySet(), emptyList())

        val kinds = linkedSetOf<String>()
        val keywords = linkedSetOf<String>()

        // ① 成功词：FINAL_HINTS private → 用 evidenceKinds 的 SUCCESS_WORD 近似（见类注释）
        if (PaymentEvidence.evidenceKinds(text).contains(PaymentEvidence.KIND_SUCCESS_WORD)) {
            kinds += PaymentEvidence.KIND_SUCCESS_WORD
            keywords += matchedKeywords(text, SUCCESS_HINTS)
        }

        // ② 严格单号：冻结对象只读引用，标签 + 长数字才算，列表页直接 false
        if (StrictOrderId.hasOrderId(text)) {
            kinds += PaymentEvidence.KIND_ORDER_ID
            keywords += matchedKeywords(text, StrictOrderId.DEFAULT_HINTS)
        }

        // ③ 语义金额：只认 MoneyKey 能归一到「分」的真实金额，绝不猜金额
        if (MoneyKey.fenOf(text) != null) {
            kinds += PaymentEvidence.KIND_AMOUNT
            val token = MoneyKey.firstToken(text)
            if (token.isNotBlank()) keywords += token
        }

        // ④ 商户标签行：明确的「收款方 / 商户全称 / 商户： / 商家」等标签
        if (MERCHANT_LABELS.any { text.contains(it) }) {
            kinds += PaymentEvidence.KIND_MERCHANT_LABEL
            keywords += matchedKeywords(text, MERCHANT_LABELS)
        }

        val decision = when (kinds.size) {
            0 -> Decision.DISCARD
            1 -> Decision.NEEDS_CONFIRM
            else -> Decision.ALLOW_AUTO
        }
        return Verdict(decision, kinds, keywords.toList())
    }

    /** 供 looksLikeReceipt 兜底路径同步接入：只有「双证据」才允许自动。 */
    fun allowsAuto(text: String): Boolean = evaluate(text).decision == Decision.ALLOW_AUTO

    /**
     * 长标签优先去重：命中「商户全称」后不再重复记「商户」，
     * 保证同一类只留真正命中的关键词字符串，且不含完整屏幕文本。
     */
    private fun matchedKeywords(text: String, labels: List<String>): List<String> {
        val hits = linkedSetOf<String>()
        for (label in labels.sortedByDescending { it.length }) {
            if (text.contains(label) && hits.none { it.contains(label) }) hits += label
        }
        return hits.toList()
    }
}
