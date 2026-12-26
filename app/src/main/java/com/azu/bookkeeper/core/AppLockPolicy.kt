package com.azu.bookkeeper.core

/** 应用入口与诊断页共享同一解锁期限。时钟回拨不能延长授权。 */
object AppLockPolicy {
    private const val TIMEOUT_MS = 5 * 60_000L

    fun permits(enabled: Boolean, lastUnlock: Long, now: Long): Boolean =
        !enabled || (lastUnlock > 0 && now >= lastUnlock && now - lastUnlock <= TIMEOUT_MS)
}
