package com.azu.bookkeeper.ui.quick

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** 系统读屏 Binder 调用不一定响应取消。只等待到截止时间，迟到的结果不会交给入账回调。 */
internal suspend fun <T : Any> CoroutineScope.awaitCapture(
    timeoutMs: Long,
    operation: suspend () -> T
): T? {
    val task = async { operation() }
    return try {
        withTimeoutOrNull(timeoutMs) { task.await() }
    } catch (cancelled: CancellationException) {
        // 通道自身超时也必须给用户结果。调用方销毁时仍传播取消。
        currentCoroutineContext().ensureActive()
        null
    } finally {
        task.cancel()
    }
}
