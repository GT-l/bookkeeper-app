package com.azu.bookkeeper.automation.pipeline

/**
 * PipelineParser 注册表（v1.4.0）。
 *
 * 把 PageSignatureEntity.parser（全限定类名）映射到具体 Parser 实例。
 * 解析器按需创建，不预加载。未找到 → PipelineParser 不存在（配置错误）。
 *
 * v1.4.0 先注册 Parser 的占位实现（全部 needsReviewReason="Parser 未验证，观察模式"），
 * 确保链路打通——未来每新增一个经过真实样本验证的 Parser，替换这里即可。
 */
object ParserRegistry {

    private val registry: Map<String, () -> PipelineParser> = mapOf(
        "com.azu.bookkeeper.automation.pipeline.WechatPaymentParser" to { WechatPaymentParser() },
        "com.azu.bookkeeper.automation.pipeline.AlipayPaymentParser" to { AlipayPaymentParser() },
        "com.azu.bookkeeper.automation.pipeline.UnionPayParser" to { UnionPayParser() },
        "com.azu.bookkeeper.automation.pipeline.MeituanOrderParser" to { MeituanOrderParser() },
        "com.azu.bookkeeper.automation.pipeline.ElemeOrderParser" to { ElemeOrderParser() },
        "com.azu.bookkeeper.automation.pipeline.DidiRideParser" to { DidiRideParser() },
        "com.azu.bookkeeper.automation.pipeline.GaodeRideParser" to { GaodeRideParser() },
        "com.azu.bookkeeper.automation.pipeline.CtripOrderParser" to { CtripOrderParser() },
        "com.azu.bookkeeper.automation.pipeline.KfcOrderParser" to { KfcOrderParser() },
        "com.azu.bookkeeper.automation.pipeline.BankExpenseParser" to { BankExpenseParser() }
    )

    fun get(parserName: String): PipelineParser? =
        registry[parserName]?.invoke()
}
