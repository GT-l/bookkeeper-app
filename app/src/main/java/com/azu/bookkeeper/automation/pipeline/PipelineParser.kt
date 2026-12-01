package com.azu.bookkeeper.automation.pipeline

/**
 * 统一 Parser 接口（v1.4.0）。
 *
 * 每个平台每个场景一个实现：
 * - WechatPaymentParser（微信商户付款详情）
 * - AlipayPaymentParser（支付宝付款成功详情）
 * - MeituanOrderParser（美团订单详情页）
 * - DidiRideParser（滴滴出行订单详情）
 * - ……
 *
 * 规则：
 * - 不允许一个通用 Parser 处理所有平台
 * - Parser 自行扩大白名单 = 禁用
 * - 关键字段缺失（amountFen / direction / transactionStatus）→ 解析失败（needsReviewReason）
 * - 不确定字段 → null，不猜测
 * - 输出必须能通过 TransactionValidator
 */
interface PipelineParser {

    /** Parser 全限定名（对应 PageSignatureEntity.parser 字段） */
    val parserName: String

    /**
     * 从页面文本解析出 ParsedTransaction。
     * 返回 ParsedTransaction 时字段缺失情况由 TransactionValidator 二次拦截。
     * 返回 null = 解析失败（不应该发生，PageSignatureMatcher 已经命中才进来；
     *             如果发生了，说明页面文本在命中签名后又变了——进人工确认）
     */
    fun parse(
        pkg: String,
        text: String,
        signature: com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity
    ): ParsedTransaction?
}
