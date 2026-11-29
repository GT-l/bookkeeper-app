package com.azu.bookkeeper.automation.ocr

/** ML Kit OCR 结果（文本源不经过 OCR，调用方传 null）。 */
data class OcrResult(
    val rawText: String,
    val confidence: Float,
    val blockCount: Int = 0,
    /** v1.3.16：识别器本身抛异常时的原因。空文本 + error 非空 = 引擎坏了，不是页面没字。 */
    val error: String? = null,
    /** v1.3.26：带坐标的文本行，供「居中标题行」版面判定使用；文本源为空。 */
    val lines: List<OcrLine> = emptyList(),
    /** v1.3.26：原图宽度（像素），用于计算居中带。0 表示未知。 */
    val pageWidth: Int = 0,
    val pageHeight: Int = 0,
    /** v1.3.28：实际生效的识别模型（zh / latin / empty），用于日志核对双语是否命中。 */
    val language: String = ""
)

/** 正则抽取出的账单字段。 */
data class ExtractedFields(
    val amountFen: Long? = null,
    val merchant: String = "",
    val billTime: Long? = null,
    val accountHint: String = ""
) {
    val hasRequiredFields: Boolean get() = amountFen != null && amountFen > 0L && billTime != null && merchant.isNotBlank()
}

/** 规则引擎命中结果。 */
data class RuleHit(
    val categoryId: Long = 0L,
    val accountId: Long = 0L,
    val keyword: String = "",
    val matched: Boolean = false
)
