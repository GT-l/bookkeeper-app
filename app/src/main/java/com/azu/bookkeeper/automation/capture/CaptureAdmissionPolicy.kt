package com.azu.bookkeeper.automation.capture

/**
 * v1.4.8（B-02）：入库前的统一准入判定（纯函数，可 JVM 单测）。
 *
 * 冻结识别器的 `directionOf` 已把提现 / 充值 / 零钱通划转标成 NEUTRAL；
 * 这里不再限定 captureType，通知 / 短信 / 截图 / 读屏一视同仁——
 * 任何来源的 NEUTRAL 事件都必须在写库前丢弃，否则会被默认 EXPENSE 记成支出。
 */
object CaptureAdmissionPolicy {

    fun isInternalTransfer(event: CaptureEvent): Boolean =
        event.direction == BillDirection.NEUTRAL.name
}
