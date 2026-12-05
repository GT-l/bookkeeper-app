package com.azu.bookkeeper.automation.classify

import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer
import com.azu.bookkeeper.domain.model.Account
import com.azu.bookkeeper.domain.model.AccountType
import com.azu.bookkeeper.domain.model.CaptureType

/**
 * 账户兜底策略（v1.4.8，纯函数，可 JVM 单测）。
 *
 * 背景：旧实现在识别不到账户时直接 `accounts.firstOrNull()`，
 * 不区分来源、账户类型与账户数量——多账户用户的一笔银行扣款可能被记到「现金」，
 * 也会让短信链路按银行 + 卡尾精配的保护（QA F-04）在精配失败时被绕过。
 *
 * 现在的口径（宁可漏记不可错记）：
 * 1. 短信源：优先用解析阶段精配出的账户；精配失败时，单账户兜底、多账户返回 null 转人工；
 * 2. 读屏 / 通知 / 截图源：账本只有一个可用账户时无条件兜底；
 *    多账户时优先匹配来源对应的「微信零钱 / 支付宝余额」账户，匹配不到返回 null，
 *    不再拿任意第一个账户静默入账；
 * 3. 返回 null 后 CaptureCoordinator 会因 `accountId <= 0` 转校对队列，不会丢账。
 */
object AccountFallbackPolicy {

    /** 账户名关键词：用户常把钱包账户建成「自定义」类型，类型匹配不到时按名称兜底。 */
    private val WALLET_NAME_HINTS = listOf(
        "微信零钱", "微信", "支付宝余额", "支付宝", "零钱", "余额"
    )

    fun resolve(
        captureType: CaptureType,
        packageName: String,
        smsAccountId: Long,
        accounts: List<Account>
    ): Long? {
        val usable = accounts.filter { it.enabled && it.accountId > 0L }
        if (usable.isEmpty()) return null
        if (captureType == CaptureType.SMS) {
            // 短信：精配成功直接用；精配失败只有单账户才兜底，
            // 多卡用户宁可转人工，也不把 B 卡扣款记到 A 卡。
            if (smsAccountId > 0L) return smsAccountId
            return if (usable.size == 1) usable.first().accountId else null
        }
        // 单账户：没有歧义，无条件兜底。
        if (usable.size == 1) return usable.first().accountId

        val preferredType = when (PaymentScreenRecognizer.normalizePackage(packageName)) {
            PaymentScreenRecognizer.WECHAT -> AccountType.WECHAT
            PaymentScreenRecognizer.ALIPAY -> AccountType.ALIPAY
            else -> null
        }
        preferredType?.let { type ->
            usable.firstOrNull { it.type == type }?.let { return it.accountId }
        }
        // 名称兜底也只在能明确指向钱包类账户时生效；多账户下匹配不到就转人工。
        return usable.firstOrNull { account ->
            WALLET_NAME_HINTS.any { account.name.contains(it) }
        }?.accountId
    }
}
