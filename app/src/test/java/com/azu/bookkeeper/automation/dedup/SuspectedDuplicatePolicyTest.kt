package com.azu.bookkeeper.automation.dedup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.4.8（B-04）：60s 同额不再无条件转人工，只有第 3 笔才转人工。 */
class SuspectedDuplicatePolicyTest {

    @Test
    fun `库内没有同额同商户时不转人工`() {
        assertFalse(SuspectedDuplicatePolicy.shouldRequestVerification(recentSame = 0))
    }

    @Test
    fun `库内已有1笔时仍按确定重复处理`() {
        assertFalse(SuspectedDuplicatePolicy.shouldRequestVerification(recentSame = 1))
    }

    @Test
    fun `库内已有2笔时本次第3笔转人工`() {
        assertTrue(SuspectedDuplicatePolicy.shouldRequestVerification(recentSame = 2))
    }
}
