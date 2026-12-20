package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.ocr.OcrTextNormalizer

/**
 * 转账 / 收款页的「收入方向」外挂判据。
 *
 * 为什么需要：冻结文件 [PaymentScreenRecognizer] 的 `directionOf` 是**转出优先**——
 * 词表 `TRANSFER_OUT_HINTS` 把「转账成功 / 已转账 / 转账给」当支出信号，且排在收入词之前。
 * 但支付宝的「别人转给我」结果页同样写「转账成功」，只是另有「收款成功 / 已存入余额」
 * 这类**收款方视角**的完成态词。旧逻辑先命中「转账成功」→ 判 EXPENSE。
 *
 * v1.5.8 首版把这一步做得太宽，导致普通支出被反判成收入（v1.5.9 回修）：
 * 1. 没有先否定「支付成功 / 付款成功 / 已支付 / 扣款成功 / 消费成功」等**支出强信号**——
 *    普通消费页同时出现「到账金额 / 入账金额 / 付款方」这类通用字段名时，
 *    会在冻结识别器的 `looksLikeIncome` 之前就被这里拦去判收入；
 * 2. 把银行/信用卡账单里的通用字段名（到账金额、入账金额、付款方）和通知标题
 *    （收款提醒、收款通知）也收进收入词表，命中面过大。
 *
 * v1.5.9 判据（全部只读文本、不针对商户特调，优先级从高到低）：
 * 1. 空文本 / 退款页 → null（交 RefundPageGuard / 上层既有门禁）；
 * 2. 提现、充值、零钱通 / 余额宝划转 → null（原识别器会判 NEUTRAL，不越权覆盖）；
 * 3. **支出强信号**（支付成功 / 付款成功 / 已支付 / 扣款成功 / 消费成功 …）→ **EXPENSE**，
 *    显式否决冻结词表 `looksLikeIncome` 的误报（普通消费页带「到账金额 / 入账金额 /
 *    收款提醒」等字段名时会被它判成收入）；
 * 4. 只认**确凿的收款完成态**（收款成功 / 已收钱 / 已收到转账 / 已存入你的零钱 等）；
 * 5. 收入词与付款方视角词（收款方 / 对方已收款 …）共存 → null，宁可转人工也不猜。
 *
 * 接入点（方向 → BillType 的所有汇流处）：CaptureCoordinator、LightweightCapture、
 * LearnedAutoCaptureUseCase、NotificationCaptureParser。
 */
object TransferIncomeGuard {

    /** 收款方视角：只保留确凿的「收款完成态」，不再收通用字段名与通知标题。 */
    private val INCOME_HINTS = listOf(
        "收款成功", "收款到账", "收款完成", "已收钱", "已收款", "收到转账", "收到一笔",
        "转账已接收", "已接收转账", "转账已收", "已存入你的余额", "已存入你的零钱",
        "已存入余额", "已存入零钱"
    )

    /** 付款方视角：这些词只可能出现在「我把钱转出去」的页面。 */
    private val EXPENSE_HINTS = listOf(
        "收款方", "对方已收款", "对方已收钱", "对方已领取", "已存入对方零钱",
        "已转入对方", "转账已发出", "已发出转账", "向对方付款", "转账给"
    )

    /**
     * 支出强信号：出现任何一个都说明这是消费 / 付款页，绝不覆盖成收入。
     * 比冻结文件的 EXPENSE_STRONG_HINTS 更全，并把「对方视角」词也算进来；
     * 注意不能收「转账成功」——支付宝收款页也写转账成功。
     */
    private val EXPENSE_STRONG_HINTS = listOf(
        "支付成功", "付款成功", "已支付", "扣款成功", "已扣款", "消费成功", "已消费",
        "消费", "已存入对方零钱", "向对方付款", "转账给", "已转入对方"
    )

    /** 自有账户间搬家 / 充值提现：方向交给原识别器判 NEUTRAL，这里不覆盖。 */
    private val NEUTRAL_HINTS = listOf(
        "提现", "充值", "零钱通", "余额宝", "转入余额", "转出余额"
    )

    /**
     * 返回明确的方向覆盖；null 表示「不覆盖，交给调用方原逻辑」。
     * 纯函数，可被 JVM 单测直接喂文本。
     */
    fun direction(text: String): BillDirection? {
        if (text.isBlank()) return null
        // 退款是冲正不是新交易，交给上层既有门禁，避免把退款到账当转账收入
        if (RefundPageGuard.isRefundPage(text)) return null
        val compact = compact(OcrTextNormalizer.normalize(text))
        if (compact.isBlank()) return null
        // 1) 提现 / 充值 / 余额宝划转：原路径会判 NEUTRAL，绝不在这里覆盖成收入或支出
        if (NEUTRAL_HINTS.any { compact.contains(it) }) return null
        // 2) 普通消费 / 付款页：支出强信号优先，显式返回 EXPENSE 否决 looksLikeIncome 的误报
        //    （入账金额 / 到账金额 / 收款提醒 这些通用字段名不算收款凭据）。
        if (EXPENSE_STRONG_HINTS.any { compact.contains(it) }) return BillDirection.EXPENSE
        val income = INCOME_HINTS.firstOrNull { compact.contains(it) } ?: return null
        // 3) 收款方视角与付款方视角同时出现（转账详情页）→ 不猜，保持原判
        val expense = EXPENSE_HINTS.firstOrNull { compact.contains(it) }
        if (expense != null) return null
        return BillDirection.INCOME
    }

    /** 与 RefundPageGuard 同口径：去换行与各类空白，节点读屏拆行的页面也能命中。 */
    private fun compact(text: String): String = buildString {
        text.forEach { ch ->
            if (!ch.isWhitespace() && ch != '\u3000' && ch != '\u00A0') append(ch)
        }
    }
}
