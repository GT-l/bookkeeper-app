package com.azu.bookkeeper.automation.dedup

import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer
import com.azu.bookkeeper.automation.feedback.PageFingerprint

/** 仅用于自动读屏。用户拒绝的交易和已经展示的确认卡不应被下一帧重新触发。 */
class ScreenRepeatGuard {
    private val until = LinkedHashMap<String, Long>()

    private fun key(pkg: String, text: String): String {
        val app = PaymentScreenRecognizer.normalizePackage(pkg)
        val reference = ReceiptMatch.ids(text).firstOrNull()
        if (reference != null) return "$app|$reference"
        val time = com.azu.bookkeeper.automation.capture.ReceiptTimeResolver.transactionTimeKey(text)
        return PageFingerprint.of(app, text) + "|" + MoneyKey.keyOf(text) + "|" + time
    }

    @Synchronized fun rejected(pkg: String, text: String, now: Long) {
        if (text.isNotBlank()) remember("wrong|" + key(pkg, text), now + 600_000L)
    }

    @Synchronized fun skip(pkg: String, text: String, now: Long): Boolean =
        (until["wrong|" + key(pkg, text)] ?: 0L) > now

    @Synchronized fun claimPrompt(bookId: Long, pkg: String, text: String, now: Long): Boolean {
        if (text.isBlank()) return true
        val key = "prompt|$bookId|" + key(pkg, text)
        if ((until[key] ?: 0L) > now) return false
        remember(key, now + 90_000L)
        return true
    }

    private fun remember(key: String, deadline: Long) {
        until[key] = deadline
        if (until.size > 256) until.remove(until.keys.first())
    }

    companion object {
        val shared = ScreenRepeatGuard()
    }
}
