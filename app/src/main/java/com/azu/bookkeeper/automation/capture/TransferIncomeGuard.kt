package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.ocr.OcrTextNormalizer

/**
 * v1.5.8：转账 / 收款页的「收入方向」外挂判据。
 *
 * 为什么需要：冻结文件 [PaymentScreenRecognizer] 的 `directionOf` 是**转出优先**——
 * 词表 `TRANSFER_OUT_HINTS` 把「转账成功 / 已转账 / 转账给」当支出信号，且排在收入词之前。
 * 但支付宝的「别人转给我」结果页同样写「转账成功」，只是另有「收款成功 / 已存入余额 /
 * 付款方」这类**收款方视角**的词。旧逻辑先命中「转账成功」→ 判 EXPENSE，于是
 * 「支付宝转账收入」被记成支出（用户反复反馈）。
 *
 * 为什么不改冻结词表：PaymentScreenRecognizer 的 SHA 被 scripts/verify_v1_4_2.py 钉住，
 * 直接改会红门禁；且「转账成功」在转出侧确实合法（见既有用例
 * `支付宝转账成功记支出`：转账成功 + 收款方：小李 = 支出）。两难只能靠**结构判据**分流。
 *
 * 判据（优先级从高到低，全部只读文本、不针对商户特调）：
 * 1. 退款页 → null（交 RefundPageGuard / 调用方既有门禁处理，这里不越权）；
 * 2. **收款方视角**强凭据（收款成功 / 已存入余额 / 付款方 / 收到转账 …）命中，
 *    且无**付款方视角**强凭据（收款方 / 对方已收款 / 已存入对方 …）→ INCOME；
 * 3. 双方视角词共存（转账详情页常同时出现双方）→ null，保持冻结文件原判，宁可转人工也不猜。
 *
 * 接入点（方向 → BillType 的所有汇流处）：CaptureCoordinator、LightweightCapture、
 * LearnedAutoCaptureUseCase、NotificationCaptureParser。
 */
object TransferIncomeGuard {

    /** 收款方视角：这些词只可能出现在「我收到钱」的页面。 */
    private val INCOME_HINTS = listOf(
        "收款成功", "收款到账", "收款完成", "已收钱", "已收款", "收到转账", "收到一笔",
        "转账已接收", "已接收转账", "转账已收", "已存入余额", "已存入你的余额",
        "已存入零钱", "已存入你的零钱", "入账金额", "到账金额", "二维码收款",
        "收款提醒", "收款通知", "付款方"
    )

    /** 付款方视角：这些词只可能出现在「我把钱转出去」的页面。 */
    private val EXPENSE_HINTS = listOf(
        "收款方", "对方已收款", "对方已收钱", "对方已领取", "已存入对方零钱",
        "已转入对方", "转账已发出", "已发出转账", "向对方付款", "转账给"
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
        val income = INCOME_HINTS.firstOrNull { compact.contains(it) }
        val expense = EXPENSE_HINTS.firstOrNull { compact.contains(it) }
        // 双方视角同时出现：转账详情页会同时列「收款方 / 付款方」，无法据此定方向 → 不覆盖
        if (income != null && expense != null) return null
        if (income != null) return BillDirection.INCOME
        // 只有付款方视角词时也不覆盖：冻结文件原本就判 EXPENSE，无需重复表态
        return null
    }

    /** 与 RefundPageGuard 同口径：去换行与各类空白，节点读屏拆行的页面也能命中。 */
    private fun compact(text: String): String = buildString {
        text.forEach { ch ->
            if (!ch.isWhitespace() && ch != '\u3000' && ch != '\u00A0') append(ch)
        }
    }
}
