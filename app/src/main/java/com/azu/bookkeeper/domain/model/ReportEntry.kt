package com.azu.bookkeeper.domain.model

/** 统计口径只依赖收支、时间与来源。报表无需载入 OCR、图片、标签或备注。 */
interface ReportEntry {
    val billTime: Long
    val amountFen: Long
    val billType: BillType
    val source: BillSource
    val categoryId: Long
    val isAdjustment: Boolean get() = source == BillSource.ADJUSTMENT
}

data class ReportRow(
    override val billTime: Long,
    override val amountFen: Long,
    val typeCode: Int,
    override val categoryId: Long,
    val sourceCode: Int
) : ReportEntry {
    override val billType get() = BillType.fromCode(typeCode)
    override val source get() = BillSource.fromCode(sourceCode)
}
