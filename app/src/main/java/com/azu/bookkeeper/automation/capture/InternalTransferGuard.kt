package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.ocr.OcrTextNormalizer

/**
 * v1.7.10：自有账户之间搬家的页面硬门禁（零钱提现 / 零钱充值 / 零钱通 · 余额宝划转）。
 *
 * 为什么需要：
 * 冻结文件 [PaymentScreenRecognizer] 的 WITHDRAW_HINTS 只收「零钱提现 / 提现成功 / 提现到账」
 * 这类完整词。真机实测中，提现详情页 / 提现记录帧经常只读到「提现 + 到账银行卡 + 金额」，
 * 词表命中不了 → 页面被当普通交易页；金额带负号又满足 `direction()` 的符号判定，
 * 于是同一笔提现既被标 internalTransfer 丢弃，又从另一链路按支出落库（总支出翻倍）。
 *
 * 做法与 [RefundPageGuard] 一致：不改冻结词表，在唯一汇流点（CaptureCoordinator）用
 * 页面结构硬拦。命中一律不自动记账，只给一张「已跳过」轻提示。
 *
 * 只对微信 / 支付宝生效：其它 App（拼多多、抖音）里的「提现」是用户真实到手的收入，
 * 不能一起拦掉。
 */
object InternalTransferGuard {

    /** 只有这两个钱包里的提现 / 充值 / 零钱通 / 余额宝才必然是自有账户间搬家。 */
    private val walletPackages = setOf(
        PaymentScreenRecognizer.WECHAT,
        PaymentScreenRecognizer.ALIPAY
    )

    /** 一旦出现即证明页面是自有账户划转，不需要再找其它字段。 */
    private val strongHints = listOf(
        "零钱提现", "提现成功", "提现到账", "提现已到账", "提现受理", "提现单号",
        "提现金额", "提现方式", "提现到银行卡", "提现到账银行卡", "提现服务费",
        "提现记录", "提现进度", "已到账银行卡",
        "零钱充值", "充值到零钱", "充值到余额",
        // 零钱通 / 余额宝只在「转入 · 转出」时才是划转；它们当支付方式时是真实支出，不能拦。
        "零钱通转入", "零钱通转出", "转入零钱通", "转出零钱通", "自动转入零钱通",
        "余额宝转入", "余额宝转出", "转入余额宝", "转出余额宝", "自动转入余额宝",
        // 「零钱明细」是钱包流水列表：一次识屏会同时看到多笔，记下任意一行都是错的。
        "零钱明细"
    )

    /** 裸「提现」必须与单据字段共现才拦，避免说明性文案（如提现规则）误伤。 */
    private val receiptFields = listOf(
        "到账时间", "支付时间", "交易单号", "订单号", "银行卡", "服务费",
        "零钱", "余额", "明细", "记录", "预计", "手续费"
    )

    fun shouldSkipAutoRecord(pkg: String, text: String): Boolean {
        if (text.isBlank()) return false
        if (PaymentScreenRecognizer.normalizePackage(pkg) !in walletPackages) return false
        val compact = compact(OcrTextNormalizer.normalize(text))
        if (compact.isBlank()) return false
        if (strongHints.any { it in compact }) return true
        return "提现" in compact && receiptFields.any { it in compact }
    }

    /** 去空白后匹配：节点读屏常把「提现 成功」拆成两行，与冻结文件的 compact 口径对齐。 */
    private fun compact(text: String): String = buildString {
        text.forEach { ch ->
            if (!ch.isWhitespace() && ch != '\u3000' && ch != '\u00A0') append(ch)
        }
    }
}
