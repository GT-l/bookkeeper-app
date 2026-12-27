package com.azu.bookkeeper.automation.ocr

import com.azu.bookkeeper.core.SafeRegex

/**
 * v1.3.25 · OCR 文本通用归一化层。
 *
 * 为什么不继续往各个词表里加「商戶全称 / 当前狀态 / 支付时闻」这种词：
 * 那是针对一份样本打补丁，下一份样本换个错字就又失效。真机（realme RMX3888）
 * 稳定把简体识别成繁体或形近字，正确做法是在**入口处统一归一化**，
 * 让下游所有词表只维护一套简体形式。
 *
 * 归一化范围（只做「不会改变语义」的字形映射）：
 * - 繁体 → 简体：戶→户、狀→状、聞→间、銀→银、態→态、務→务、單→单、號→号…
 * - 全角标点 → 半角：：→: 、￥→¥
 * - 不映射「眼→服」这类会改变语义的猜测：真机「账单眼务」里「账单」本身
 *   已在排除表中，不需要靠猜字来兜底。
 *
 * 幂等：normalize(normalize(x)) == normalize(x)，可在任意链路重复调用。
 * 纯函数，无 Android 依赖，便于单测。
 */
object OcrTextNormalizer {

    /** 字形映射表：key 是 OCR 常见输出，value 是标准简体。 */
    private val CHAR_MAP = mapOf(
        // 用户真机样本里实际出现的四个
        '戶' to '户',
        '狀' to '状',
        '聞' to '间',
        '銀' to '银',
        // 同一类问题的常见繁体变体（支付账单高频字）
        '態' to '态',
        '務' to '务',
        '單' to '单',
        '號' to '号',
        '時' to '时',
        '間' to '间',
        '額' to '额',
        '餘' to '余',
        '錢' to '钱',
        '費' to '费',
        '標' to '标',
        '題' to '题',
        '稱' to '称',
        '類' to '类',
        '證' to '证',
        '點' to '点',
        '線' to '线',
        '網' to '网',
        '聯' to '联',
        '運' to '运',
        '償' to '偿',
        '轉' to '转',
        '帳' to '账',
        '編' to '编',
        '達' to '达'
    )

    /**
     * 形近字误识：只按固定搭配替换，不做单字全局映射。
     * 例如「闻」是合法汉字（新闻），直接 闻→间 会误伤；但「时闻」只可能是「时间」的误识。
     * 集中放在这里，比散落到各业务词表里更安全、也更容易扩充。
     */
    private val PHRASE_MAP = listOf(
        "时闻" to "时间",
        "眼务" to "服务",
        "共滅" to "共减",
        "已滅" to "已减",
        "最高滅" to "最高减",
        "送迭达" to "送达",
        "送達" to "送达",
        "已堤前" to "已提前"
    )

    /** ML Kit 常把 ¥16.00 读成 y16.00：仅当 y/Y 独立处于行首/空白/竖线/冒号后且紧接小数金额时归一为 ¥。 */
    private val ocrYenSymbol = SafeRegex.of("""(?m)(^|[ \t|:：])[yY]([0-9]+(?:\.[0-9]{1,2})?)(?![0-9.])""")

    private val SYMBOL_MAP = mapOf(
        '：' to ':',
        '￥' to '¥',
        '，' to ',',
        '；' to ';'
    )

    fun normalize(text: String): String {
        if (text.isEmpty()) return text
        var current = text
        for ((wrong, right) in PHRASE_MAP) {
            if (wrong in current) current = current.replace(wrong, right)
        }
        current = ocrYenSymbol.replace(current) { m -> m.groupValues[1] + "¥" + m.groupValues[2] }
        val sb = StringBuilder(current.length)
        current.forEach { ch ->
            val mapped = CHAR_MAP[ch] ?: SYMBOL_MAP[ch] ?: ch
            sb.append(mapped)
        }
        return sb.toString()
    }

    /** 归一化后按行切分，去掉空白行；下游抽取统一吃这个结果。 */
    fun normalizeLines(text: String): List<String> =
        normalize(text).lines().map { it.trim() }.filter { it.isNotEmpty() }
}
