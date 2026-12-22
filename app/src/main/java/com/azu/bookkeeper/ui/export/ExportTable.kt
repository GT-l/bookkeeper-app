package com.azu.bookkeeper.ui.export

import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Money
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillType

/** 导出表格：表头 + 数据行，CSV / XLSX 共用同一份内容，回读金额与方向一致。 */
data class ExportTable(
    val header: List<String>,
    val rows: List<List<String>>
)

/** 纯函数：把账单列表映射成导出表格（不依赖 Android，可被 JVM 单测直接校验）。 */
object ExportTableBuilder {

    fun build(
        fields: List<ExportField>,
        bills: List<Bill>,
        categoryNames: Map<Long, String>,
        accountNames: Map<Long, String>
    ): ExportTable = ExportTable(
        header = fields.map { it.label },
        rows = bills.map { bill -> fields.map { field -> cellOf(bill, field, categoryNames, accountNames) } }
    )

    fun cellOf(
        bill: Bill,
        field: ExportField,
        categoryNames: Map<Long, String>,
        accountNames: Map<Long, String>
    ): String = when (field) {
        ExportField.TIME -> DateTimeUtils.format(bill.billTime, "yyyy-MM-dd HH:mm:ss")
        ExportField.TYPE -> bill.billType.label
        ExportField.AMOUNT -> Money.toYuan(bill.amountFen).toPlainString()
        ExportField.CATEGORY -> categoryNames[bill.categoryId].orEmpty()
        ExportField.ACCOUNT_FROM -> accountNames[bill.accountFrom].orEmpty()
        ExportField.ACCOUNT_TO -> if (bill.billType == BillType.TRANSFER) accountNames[bill.accountTo].orEmpty() else ""
        ExportField.REMARK -> bill.remark
        ExportField.SOURCE -> bill.source.label
    }
}
