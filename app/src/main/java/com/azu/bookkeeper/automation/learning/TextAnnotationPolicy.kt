package com.azu.bookkeeper.automation.learning

/**
 * v1.5.1：页面文字逐行标注的纯函数策略（无 Android 依赖，可 JVM 单测）。
 *
 * 设计要点：
 * 1. 用户标注的是「原文行」，不是行号——页面文案改版后行号会漂移，原文行更稳；
 *    同一行文字在别的位置出现仍能命中。
 * 2. 标注行必须是识别文字里**真实存在**的一行，防止上层传入脏数据污染配置文件。
 * 3. 方向只有 EXPENSE（支付）/ INCOME（收款）两种，别的值一律视为未确认。
 */
object TextAnnotationPolicy {

    /** 用户选择要标注的字段。 */
    enum class Field { AMOUNT, PURPOSE, REMARK }

    const val DIRECTION_EXPENSE = "EXPENSE"
    const val DIRECTION_INCOME = "INCOME"

    /**
     * 把多行原文按用户选择归一化成稳定的标注行。
     * @return 原文行（trim 后）；行不存在或为空时返回空串（= 未标注）。
     */
    fun normalizeLine(rawText: String, line: String): String {
        val target = line.trim()
        if (target.isEmpty()) return ""
        val lines = splitLines(rawText)
        return lines.firstOrNull { it == target } ?: ""
    }

    /** 逐行展示用的文本列表：保留原始顺序，去掉纯空行，不裁剪非空行内容。 */
    fun splitLines(rawText: String): List<String> =
        rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** 方向归一化：只接受两种合法值，其余返回空串。 */
    fun normalizeDirection(direction: String): String = when (direction.trim().uppercase()) {
        DIRECTION_EXPENSE -> DIRECTION_EXPENSE
        DIRECTION_INCOME -> DIRECTION_INCOME
        else -> ""
    }

    /** 标注是否足以作为「下次识别依据」：至少标了金额或用途其中一项。 */
    fun isUsable(
        amountLine: String,
        purposeLine: String,
        remarkLine: String,
        direction: String
    ): Boolean = amountLine.isNotBlank() || purposeLine.isNotBlank() ||
        remarkLine.isNotBlank() || direction.isNotBlank()
}
