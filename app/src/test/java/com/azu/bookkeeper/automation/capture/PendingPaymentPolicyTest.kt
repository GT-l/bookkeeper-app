package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.3.31 P0-4：收银台缓存防污染。 */
class PendingPaymentPolicyTest {

    private val now = 1_800_000_000_000L
    private val wechat = "com.tencent.mm"

    private fun item(
        pkg: String = wechat,
        fen: Long = 2160L,
        merchant: String = "喜茶",
        at: Long = now - 1_000L
    ) = PendingPayment(pkg, fen, merchant, at)

    @Test
    fun `同包名短窗内可用`() {
        assertTrue(PendingPaymentPolicy.shouldUse(item(), wechat, null, now))
    }

    @Test
    fun `包名不同一律不用`() {
        assertFalse(PendingPaymentPolicy.shouldUse(item(pkg = wechat), "com.ss.android.ugc.aweme", null, now))
    }

    @Test
    fun `成功页金额与缓存冲突时整条丢弃`() {
        assertFalse(PendingPaymentPolicy.shouldUse(item(), wechat, 4990L, now))
    }

    @Test
    fun `成功页金额一致时可用`() {
        assertTrue(PendingPaymentPolicy.shouldUse(item(), wechat, 2160L, now))
    }

    @Test
    fun `超过五分钟过期`() {
        assertTrue(PendingPaymentPolicy.isExpired(item(at = now - 6 * 60_000L), now))
        assertFalse(PendingPaymentPolicy.shouldUse(item(at = now - 6 * 60_000L), wechat, null, now))
    }

    @Test
    fun `超过短窗不用但仍在TTL内`() {
        assertFalse(PendingPaymentPolicy.shouldUse(item(at = now - 90_000L), wechat, null, now))
    }

    @Test
    fun `空条目不产生价值`() {
        assertFalse(PendingPaymentPolicy.shouldUse(item(fen = 0L, merchant = ""), wechat, null, now))
    }
}
