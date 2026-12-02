package com.azu.bookkeeper.automation.pipeline

/**
 * 交易校验器（v1.4.0）——Parser 输出的最后一道闸。
 *
 * 必须满足：
 * 1. direction ∈ { expense, income, neutral }
 * 2. amountFen >= 100（最低 1 元；一分钱不算）
 * 3. transactionStatus 是明确成功态
 * 4. 方向证据一致（无冲突）
 * 5. confidence >= 阈值（默认 0.55）
 *
 * 任何一项不满足 → 强制进 needsReviewReason，不自动入账。
 */
object TransactionValidator {

    const val MIN_AMOUNT_FEN = 100L            // 最低 1 元
    const val MIN_CONFIDENCE = 0.55f            // 最低置信度

    /** 明确成功状态（可进自动入账） */
    private val SUCCESS_STATUSES = setOf(
        "支付成功", "付款成功", "交易成功", "扣款成功", "已支付",
        "支付完成", "已完成", "已送达", "已核销", "已消费",
        "已服务", "已乘车", "已取票", "已入住", "已制作完成",
        "支付成功", "交易成功"
    )

    private val EXPENSE_DIRECTION_WORDS = listOf(
        "转账给", "向对方转账", "发出红包", "付款成功",
        "支付成功", "消费成功", "扣款成功", "资金转出",
        "支出", "实付款", "实付金额"
    )

    // v1.4.2+：移除「退款到账」——退款是冲正不是新收入。冻结词表的同类问题由
    // RefundPageGuard 在入账汇流点兜底；这里同步口径，避免观察模式审核被误导。
    private val INCOME_DIRECTION_WORDS = listOf(
        "向我转账", "收到转账", "收到红包", "已领取",
        "已存入零钱", "收款成功", "已到账",
        "入账成功", "资金转入", "收入"
    )

    data class ValidationResult(
        val ok: Boolean,
        /** 自动入账与否 —— 签名 verified=true 且 Parser 也返回了 auto_commit 条件 */
        val autoCommit: Boolean,
        val needsReviewReason: String?
    )

    fun validate(
        tx: ParsedTransaction,
        signature: com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity,
        text: String
    ): ValidationResult {
        // 1. direction 校验
        if (tx.direction !in setOf("expense", "income", "neutral")) {
            return ValidationResult(false, false, "方向非法: ${tx.direction}")
        }

        // 2. 金额下限
        if (tx.amountFen < MIN_AMOUNT_FEN) {
            return ValidationResult(false, false, "金额过低: ${tx.amountFen}分")
        }

        // 3. 成功状态
        if (tx.transactionStatus !in SUCCESS_STATUSES) {
            return ValidationResult(false, false,
                "状态非成功: ${tx.transactionStatus}")
        }

        // 4. 方向证据一致性 —— 不能同时命中收入+支出
        val expenseHit = EXPENSE_DIRECTION_WORDS.count { text.contains(it) }
        val incomeHit = INCOME_DIRECTION_WORDS.count { text.contains(it) }
        if (expenseHit > 0 && incomeHit > 0) {
            return ValidationResult(false, false,
                "方向证据冲突: expense=$expenseHit income=$incomeHit")
        }

        // 5. 置信度
        if (tx.confidence < MIN_CONFIDENCE) {
            return ValidationResult(false, false,
                "置信度不足: ${tx.confidence} < $MIN_CONFIDENCE")
        }

        // 6. verified → autoCommit 只有双 true 才自动入账
        val autoCommit = signature.verified && signature.autoCommit && tx.direction != "neutral"
        val reason = if (autoCommit) null else buildString {
            if (!signature.verified) append("签名未验证; ")
            if (!signature.autoCommit) append("autoCommit=false; ")
            if (tx.direction == "neutral") append("方向中立; ")
        }.trim().ifEmpty { null }

        return ValidationResult(ok = true, autoCommit = autoCommit, needsReviewReason = reason)
    }
}
