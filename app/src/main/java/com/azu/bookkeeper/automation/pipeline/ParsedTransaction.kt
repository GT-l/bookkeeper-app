package com.azu.bookkeeper.automation.pipeline

import com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity

/**
 * 统一交易数据模型（v1.4.0）。
 *
 * 所有 Parser（WechatPaymentParser / AlipayPaymentParser / MeituanOrderParser ……）
 * 输出都必须是这个结构。
 *
 * 金额全部用 Long（分）——与现有 BillEntity.amountFen 口径一致，
 * 禁止用浮点数。
 *
 * 字段缺失时标记为 null，**不猜测**。
 *
 * Parser 输出还必须通过 TransactionValidator 校验（方向/状态/金额/去重），
 * 校验不过即进人工确认。
 */
data class ParsedTransaction(
    val platformId: String,
    val scene: String,

    /** 'expense' / 'income' / 'neutral' —— 由明确的交易语义确定，禁止模糊判断 */
    val direction: String,

    /** 金额（分），必须 >= 100（最低 1 元） */
    val amountFen: Long,

    val merchantName: String?,
    val productName: String?,

    /** 页面上的真实支付时间（毫秒），不是识屏时刻 */
    val transactionTime: Long?,

    val paymentMethod: String?,
    val platformOrderId: String?,
    val merchantOrderId: String?,

    /** 必须是明确成功状态（支付成功 / 已支付 / 交易成功 / 已完成 / 已送达 ……） */
    val transactionStatus: String,

    val sourcePackage: String,
    val pageSignatureId: String,
    val parserVersion: String,

    /** Parser 返回的原始置信度（0..1） */
    val confidence: Float,

    /** 原始页面文本（脱敏后），供追溯和人工审核 */
    val rawTextPreview: String,

    /** 需要人工确认的原因；null = 自动入账条件都满足 */
    val needsReviewReason: String? = null
)
