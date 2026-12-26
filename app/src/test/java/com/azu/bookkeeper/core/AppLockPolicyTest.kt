package com.azu.bookkeeper.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockPolicyTest {
    @Test fun disabledAndFreshUnlockPermitAccess() {
        assertTrue(AppLockPolicy.permits(false, 0, 900_000))
        assertTrue(AppLockPolicy.permits(true, 1, 300_001))
    }

    @Test fun absentExpiredOrFutureUnlockFailsClosed() {
        assertFalse(AppLockPolicy.permits(true, 0, 1))
        assertFalse(AppLockPolicy.permits(true, 1, 300_002))
        assertFalse(AppLockPolicy.permits(true, 2, 1))
    }
}
