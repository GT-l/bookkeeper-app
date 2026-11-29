package com.azu.bookkeeper.automation.ocr

/**
 * v1.3.28：中英双语识别的取舍与合并规则（纯函数，可 JVM 单测）。
 *
 * 背景：ML Kit 的中文模型认识拉丁字母，但那是「顺带认识」——整页英文的小票、
 * 或者「中文标签 + 英文商户名」的混排账单上，它经常只吐出零散几个字符，
 * 甚至把 `Apple Store` 认成 `Ap le S ore`。反过来，纯拉丁模型识别中文页面会得到一堆噪声。
 *
 * 做法不是「换语言」，而是**两模型互补**：
 * 1. 先跑中文模型（覆盖绝大多数国内支付页）；
 * 2. 只要页面上出现 ≥4 个拉丁字母、或中文模型 0 字，就补跑拉丁模型；
 * 3. 按 bbox 把两次识别的**行**配对：同一行里，纯英文行取拉丁模型的文本（它对英文更准），
 *    中文行一律保留中文模型的结果；中文模型漏掉的纯英文行补进来；
 * 4. `rawText` 由合并后的行重建，行坐标完整保留给「居中标题行」版面判定。
 *
 * 纯中文页面（一个拉丁字母都没有）永远只跑一次识别，不会为每笔账多付一次推理。
 */
object OcrLanguage {

    /** 中文结果里汉字少于该值，才认为「中文模型没读懂这页」。 */
    const val MIN_CJK_FOR_CHINESE = 6

    /** 拉丁字母至少这么多，就值得补跑一次英文模型（中英混排页也算）。 */
    const val MIN_LATIN_FOR_ENGLISH = 4

    /** 两份行框重叠到这个比例才算「同一行」。 */
    const val LINE_MATCH_RATIO = 0.30

    const val ZH = "zh"
    const val LATIN = "latin"

    /** 两模型结果按行合并后的标签。 */
    const val MERGED = "zh+latin"

    fun countCjk(text: String): Int = text.count { it.code in 0x4E00..0x9FFF }

    fun countLatin(text: String): Int =
        text.count { it in 'a'..'z' || it in 'A'..'Z' }

    /** 字母 + 数字：用来比较两份识别结果「谁读出来的东西更多」。 */
    fun usefulChars(text: String): Int = text.count { it.isLetterOrDigit() }

    /**
     * 是否需要补跑英文模型。
     *
     * - 0 字：中文模型可能整页失手（英文小票），值得再试一次；
     * - 页面有 ≥4 个拉丁字母：无论是纯英文页，还是「支付成功 + Apple Store」这种混排页，
     *   都要补跑一次，否则中文模型把英文商户名读错时无从纠正；
     * - 一个拉丁字母都没有的纯中文页：不补跑，省一次推理。
     */
    fun shouldTryLatin(chineseText: String): Boolean {
        val text = chineseText.trim()
        if (text.isEmpty()) return true
        return countLatin(text) >= MIN_LATIN_FOR_ENGLISH
    }

    /** 英文模型的结果是否更好：有效字符严格更多才替换，避免两份都残缺时来回抖。 */
    fun preferLatin(chineseText: String, latinText: String): Boolean {
        if (latinText.isBlank()) return false
        // 英文模型读出了中文，说明这页本来就是中文（它顺手认出来的）→ 不换
        if (countCjk(latinText) >= MIN_CJK_FOR_CHINESE) return false
        return usefulChars(latinText) > usefulChars(chineseText)
    }

    /**
     * 按行框把两份识别结果合并（中文模型的 bbox 为准）。
     *
     * - 同一行：只有当中文模型那行**不含汉字**（纯英文行）且拉丁结果有效字符更多时才替换文本，
     *   中文行绝不被拉丁噪声顶掉；
     * - 没配对的拉丁行：只在「纯英文且至少 2 个有效字符」、且 [allowAdditions] 为真时补进来。
     *   中文页面里拉丁模型常吐出 `PAY` / `OK` / 时间碎片这类噪声，绝不能给解析器当新行；
     *   只有整页几乎没汉字时才允许补充漏读的英文行。
     * - 输出按 (top, left) 排序，阅读顺序与页面一致。
     */
    fun mergeLines(
        chinese: List<OcrLine>,
        latin: List<OcrLine>,
        allowAdditions: Boolean = true
    ): List<OcrLine> {
        if (chinese.isEmpty()) {
            return if (allowAdditions) latin.filter(::isUsefulLatinLine).sortedByTopLeft() else emptyList()
        }
        if (latin.isEmpty()) return chinese.sortedByTopLeft()
        val result = chinese.toMutableList()
        val paired = BooleanArray(chinese.size)
        for (line in latin) {
            var bestIndex = -1
            var bestRatio = 0.0
            for (index in chinese.indices) {
                if (paired[index]) continue
                val ratio = overlapRatio(chinese[index], line)
                if (ratio > bestRatio) {
                    bestRatio = ratio
                    bestIndex = index
                }
            }
            if (bestIndex >= 0 && bestRatio >= LINE_MATCH_RATIO) {
                paired[bestIndex] = true
                val original = result[bestIndex]
                if (countCjk(original.text) == 0 &&
                    countCjk(line.text) < MIN_CJK_FOR_CHINESE &&
                    usefulChars(line.text) > usefulChars(original.text)
                ) {
                    result[bestIndex] = original.copy(text = line.text)
                }
            } else if (allowAdditions && isUsefulLatinLine(line)) {
                result += line
            }
        }
        return result.sortedByTopLeft()
    }

    /** 由合并后的行重建整页文本；行不可用时回退到原始中文结果。 */
    fun composeText(lines: List<OcrLine>, fallback: String): String =
        if (lines.isEmpty()) fallback
        else lines.sortedByTopLeft().joinToString("\n") { it.text }

    private fun isUsefulLatinLine(line: OcrLine): Boolean =
        countCjk(line.text) == 0 && usefulChars(line.text) >= 2

    /** 两行框的「交集 / 较小框」比例，同时考虑横向与纵向。 */
    private fun overlapRatio(a: OcrLine, b: OcrLine): Double {
        val dy = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        val dx = minOf(a.right, b.right) - maxOf(a.left, b.left)
        if (dy <= 0 || dx <= 0) return 0.0
        val h = minOf(a.height, b.height).coerceAtLeast(1)
        val w = minOf(a.width, b.width).coerceAtLeast(1)
        return (dy.toDouble() / h).coerceAtMost(1.0) * (dx.toDouble() / w).coerceAtMost(1.0)
    }

    private fun List<OcrLine>.sortedByTopLeft(): List<OcrLine> =
        sortedWith(compareBy<OcrLine>({ it.top }, { it.left }))

    /** 结果语言标签，写进日志，方便确认到底哪条链路生效。 */
    fun label(chineseText: String, usedLatin: Boolean): String = when {
        usedLatin -> LATIN
        chineseText.isBlank() -> "empty"
        else -> ZH
    }
}
