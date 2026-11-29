package com.azu.bookkeeper.automation.capture

/**
 * v1.3.28：同一屏重复 OCR 的省电闸门（纯函数，可 JVM 单测）。
 *
 * 背景：微信账单页无障碍节点为空，只能靠截图 OCR。为了让「用户点开账单」能及时被识别，
 * 主动扫描每 2.5s 读一次节点、每 15s 允许截一次图。但用户常常就停在那一页看，
 * 屏没变却每 15s 跑一次全屏 OCR（整页检测 + 中文/英文模型），纯属重复劳动。
 *
 * 这里用截图帧指纹做判断：**连续两次指纹相同、且间隔在 [SAME_SCREEN_SKIP_MS] 内 → 跳过 OCR**。
 * 只跳过「重跑识别」这一步，截图照样只截这一次；一旦翻页 / 弹窗 / 金额变化，指纹变了立刻恢复。
 *
 * 为什么不干脆延长节流：延长会让「换了一笔账单」也要等更久才被识别。
 * 指纹闸门按内容判断，翻页立即生效，体验与省电两头都要。
 */
object ScreenDigestGuard {

    /** 同一画面在此窗口内不重复跑 OCR。 */
    const val SAME_SCREEN_SKIP_MS = 120_000L

    /**
     * @param previousDigest 上次真正跑过 OCR 的帧指纹（0 = 还没有）
     * @param currentDigest  本次截图的帧指纹（0 = 无法计算，按「不同」处理）
     */
    fun shouldSkip(
        previousDigest: Long,
        currentDigest: Long,
        elapsedMs: Long,
        windowMs: Long = SAME_SCREEN_SKIP_MS
    ): Boolean {
        if (previousDigest == 0L || currentDigest == 0L) return false
        if (previousDigest != currentDigest) return false
        // 时钟回拨（elapsed < 0）时按「刚见过」处理：宁可少跑一次，也不要因时间跳变反复 OCR
        return elapsedMs < windowMs
    }
}
