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

    /** v1.5.4：金额候选里的数字 token（可带负号）；不用字符类，避开 ICU 解析差异。 */
    private val AMOUNT_TOKEN = com.azu.bookkeeper.core.SafeRegex.of("-?\\d+(?:\\.\\d+)?")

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

    /**
     * v1.5.7：把「多行拼接」的标注（备注 / 商品多选，用 [JOIN_SEP] 连成一行）逐段归一化。
     * 每段都必须是 rawText 里真实存在的一行，否则丢掉该段——杜绝脏样本；
     * 全部无效时返回空串。返回时同样用 [JOIN_SEP] 拼回，保持「选中顺序 = 拼接顺序」。
     */
    fun normalizeLineList(rawText: String, joined: String): String {
        if (joined.isBlank()) return ""
        val lines = splitLines(rawText)
        return joined.split(JOIN_SEP)
            .map { it.trim() }
            .filter { it.isNotEmpty() && it in lines }
            .distinct()
            .joinToString(JOIN_SEP)
    }

    /** 拼接符：与标注页 / 编辑页备注多选保持一致。 */
    const val JOIN_SEP = " · "

    /** 逐行展示用的文本列表：保留原始顺序，去掉纯空行，不裁剪非空行内容。 */
    fun splitLines(rawText: String): List<String> =
        rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** 只在当前页面重新定位上次选中的字段，排除原价、余额和多个实付值。 */
    fun currentAmount(previous: String, marked: String, current: String): Long? {
        val index = splitLines(previous).indexOf(marked.trim())
        val lines = splitLines(current)
        val line = lines.getOrNull(index) ?: return null
        val paid = com.azu.bookkeeper.automation.ocr.PaidAmount
        if (paid.unsafe(current) || line !in paid.candidateLines(lines)) return null
        paid.resolved(current)?.let { return it }
        if (com.azu.bookkeeper.automation.feedback.PageFingerprint.normalize(line) !=
            com.azu.bookkeeper.automation.feedback.PageFingerprint.normalize(marked)) return null
        val digits = amountDigits(line) ?: return null
        return com.azu.bookkeeper.core.Money.parse(digits)?.takeIf { it in 1L until 10_000_000L }
    }

    /**
     * v1.5.4：金额候选行的「纯数值」——去掉 `¥￥`、`-`、`＋`、逗号、「元」和空白，
     * 只留第一个数字（含小数）。识别成 `-5.95` 的行会给出 `5.95`，点击即可填入金额；
     * 没有数字 / 数字非正时返回 null，调用方据此把该行排除出金额候选。
     *
     * 用显式字符替换而不是带 `\\s` 的字符类：Android 17 ICU 对后者解析不一致，会崩类初始化。
     */
    fun amountDigits(line: String): String? {
        if (line.isBlank()) return null
        // 先剥掉「日期 / 时间 / 单号」这类本来就不该当金额的整行，避免把 2026-12-07 抽成金额
        if (DATE_OR_ID_LINE.containsMatchIn(line)) return null
        var s = line.trim()
        for (ch in SIGN_SYMBOLS) s = s.replace(ch.toString(), "")
        s = s.replace("元", "").replace("，", "").replace(",", "")
        s = s.replace("\u00A0", "").replace("\t", "").replace(" ", "")
        val match = AMOUNT_TOKEN.find(s) ?: return null
        val digits = match.value.trim('.')
        if (digits.isEmpty()) return null
        val value = digits.toDoubleOrNull() ?: return null
        return if (value > 0.0) digits else null
    }

    private val SIGN_SYMBOLS = charArrayOf('¥', '￥', '-', '−', '＋', '+')
    private val DATE_OR_ID_LINE = com.azu.bookkeeper.core.SafeRegex.of(
        "\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}|\\d{1,2}:\\d{2}|\\d{6,}"
    )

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
