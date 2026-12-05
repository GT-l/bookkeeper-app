package com.azu.bookkeeper.automation.classify

import com.azu.bookkeeper.domain.model.Account
import com.azu.bookkeeper.domain.model.AccountType
import com.azu.bookkeeper.domain.model.CaptureType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** v1.4.8（B-03）：账户兜底的来源感知收窄。 */
class AccountFallbackPolicyTest {

    private fun account(
        id: Long,
        name: String,
        type: AccountType = AccountType.CUSTOM,
        enabled: Boolean = true
    ) = Account(accountId = id, bookId = 1L, name = name, type = type, enabled = enabled)

    @Test
    fun `短信精配失败不兜底`() {
        val accounts = listOf(
            account(1L, "现金"),
            account(2L, "招商银行储蓄卡", AccountType.DEBIT_CARD)
        )
        assertNull(
            AccountFallbackPolicy.resolve(
                captureType = CaptureType.SMS,
                packageName = "sms:招商银行",
                smsAccountId = 0L,
                accounts = accounts
            )
        )
    }

    @Test
    fun `短信精配失败但账本只有单账户时兜底`() {
        val accounts = listOf(account(1L, "现金"))
        assertEquals(
            1L,
            AccountFallbackPolicy.resolve(
                captureType = CaptureType.SMS,
                packageName = "sms:招商银行",
                smsAccountId = 0L,
                accounts = accounts
            )
        )
    }

    @Test
    fun `短信精配成功直接采用`() {
        val accounts = listOf(account(1L, "现金"), account(2L, "招商银行储蓄卡"))
        assertEquals(
            2L,
            AccountFallbackPolicy.resolve(
                captureType = CaptureType.SMS,
                packageName = "sms:招商银行",
                smsAccountId = 2L,
                accounts = accounts
            )
        )
    }

    @Test
    fun `单账户无条件兜底`() {
        val accounts = listOf(account(9L, "现金"))
        assertEquals(
            9L,
            AccountFallbackPolicy.resolve(
                captureType = CaptureType.ACCESSIBILITY_TEXT,
                packageName = "com.tencent.mm",
                smsAccountId = 0L,
                accounts = accounts
            )
        )
    }

    @Test
    fun `多账户微信优先零钱账户`() {
        val accounts = listOf(
            account(1L, "现金", AccountType.CASH),
            account(2L, "微信零钱", AccountType.WECHAT),
            account(3L, "招商银行", AccountType.DEBIT_CARD)
        )
        assertEquals(
            2L,
            AccountFallbackPolicy.resolve(
                captureType = CaptureType.ACCESSIBILITY_TEXT,
                packageName = "com.tencent.mm",
                smsAccountId = 0L,
                accounts = accounts
            )
        )
    }

    @Test
    fun `多账户支付宝优先余额账户`() {
        val accounts = listOf(
            account(1L, "现金", AccountType.CASH),
            account(2L, "支付宝余额", AccountType.ALIPAY),
            account(3L, "招商银行", AccountType.DEBIT_CARD)
        )
        assertEquals(
            2L,
            AccountFallbackPolicy.resolve(
                captureType = CaptureType.NOTIFICATION,
                packageName = "com.eg.android.AlipayGphone",
                smsAccountId = 0L,
                accounts = accounts
            )
        )
    }

    @Test
    fun `多账户且匹配不到钱包账户时转人工`() {
        val accounts = listOf(
            account(1L, "现金", AccountType.CASH),
            account(2L, "招商银行", AccountType.DEBIT_CARD)
        )
        assertNull(
            AccountFallbackPolicy.resolve(
                captureType = CaptureType.NOTIFICATION,
                packageName = "com.tencent.mm",
                smsAccountId = 0L,
                accounts = accounts
            )
        )
    }

    @Test
    fun `停用账户不参与兜底`() {
        val accounts = listOf(
            account(1L, "现金", AccountType.CASH, enabled = false),
            account(2L, "微信零钱", AccountType.WECHAT, enabled = false)
        )
        assertNull(
            AccountFallbackPolicy.resolve(
                captureType = CaptureType.ACCESSIBILITY_TEXT,
                packageName = "com.tencent.mm",
                smsAccountId = 0L,
                accounts = accounts
            )
        )
    }
}
