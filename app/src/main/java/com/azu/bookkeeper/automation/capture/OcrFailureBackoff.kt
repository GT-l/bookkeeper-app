package com.azu.bookkeeper.automation.capture

/**
 * v1.3.31：OCR 连续失败退避（P1-3，纯函数可单测）。
 *
 * 旧逻辑只按 15s 固定间隔重试：跨进程 OCR 初始化失败时每 15 秒再烧一次推理，
 * 用户端表现为「微信零触发但日志一直在刷」，也不是静默坏掉——需要通知可感知。
 *
 * 规则：连续失败次数越多间隔越长，上限 [MAX_INTERVAL_MS]；一旦成功立刻归零。
 * 不引入随机抖动，保证单测可复现、诊断日志可复核。
 */
object OcrFailureBackoff {

    const val BASE_INTERVAL_MS = 15_000L
    const val MAX_INTERVAL_MS = 120_000L

    /** 失败 n 次后的下一次间隔：15s → 30s → 60s → 120s。 */
    fun intervalFor(failures: Int): Long {
        if (failures <= 0) return BASE_INTERVAL_MS
        var value = BASE_INTERVAL_MS
        repeat(minOf(failures, 3)) { value = minOf(value * 2L, MAX_INTERVAL_MS) }
        return value
    }

    /** 是否该向用户推一条「识屏没在工作」的通知：连续 3 次失败才推，避免偶发误报。 */
    fun shouldNotify(failures: Int): Boolean = failures >= 3

    /** 成功后计数归零。 */
    fun onSuccess(): Int = 0

    /** 失败后计数 +1，封顶 3 防止 Long 溢出与日志数字失真。 */
    fun onFailure(previous: Int): Int = minOf(previous + 1, 3)
}
