package com.azu.bookkeeper.automation.classify

import com.azu.bookkeeper.domain.model.Tag

/**
 * v1.5.3：订单用途匹配。v1.5.6 在原「正向标签名匹配」之上加**文字双向优化**。
 *
 * 用户的「用途」就是 App 里自己建的标签（Tag）。原来的做法只做**单向**：
 * 标签名出现在商户/商品/原文里 → 命中。问题在于——用户标注时选了分类，但那行的文字
 * （比如「瑞幸咖啡」旁写的是「生椰拿铁」）里未必含分类名，单向匹配就落空，
 * 只能退到界面上的分类按钮（preferred）。
 *
 * v1.5.6 双向：
 * 1) 正向 text → tag：标签名 / 学到的关键词出现在原文里，命中得分；
 * 2) 反向 tag → text：某标签被用户标注过的文字（[learnedKeywords]）再扫一遍原文，
 *    因为这些词是用户亲手指认「这一行就是这个用途」攒下来的，比分类名更贴近真实账单。
 * 两路加权投票，preferred（用户本次标注明确选的用途）最高优先。
 *
 * 纯函数，不读库、不联网、不依赖 Android：
 * - [match] 保持原样，旧调用与旧单测行为不变（门禁依赖它）；
 * - [matchBidirectional] 是本轮新增，词库由调用方从 [PurposeKeywordStore] 取后传入。
 */
object PurposeTagResolver {

    fun normalize(name: String): String = name.trim().lowercase()

    /**
     * 原单向匹配（v1.5.3），保留兼容。
     *
     * @param tags 当前账本里用户创建的标签
     * @param text 商户 + 商品 + 页面原文
     * @param preferredTagName 标注页明确选过的用途标签名；非空时优先精确 / 包含匹配
     */
    fun match(tags: List<Tag>, text: String, preferredTagName: String = ""): Tag? {
        if (tags.isEmpty()) return null
        val haystack = normalize(text)
        val preferred = normalize(preferredTagName)
        if (preferred.isNotEmpty()) {
            // 用户教过这个页面一次，下次同页面即使抽取文本有噪声也沿用同一个标签。
            tags.firstOrNull { normalize(it.name) == preferred }?.let { return it }
        }
        if (haystack.isEmpty()) return null
        return tags
            .filter { it.name.trim().length >= 2 }
            .filter { haystack.contains(normalize(it.name)) }
            .maxByOrNull { it.name.trim().length }
    }

    /**
     * v1.5.6 双向匹配。
     *
     * @param learnedKeywords 标签名（normalize 后）→ 用户标注时攒下的关键词。
     *        由 [PurposeKeywordStore.allKeywords] 提供；传空 map 时退化为单向 + preferred。
     * @return 得分最高的标签；无任何命中返回 null（调用方据此走「未知用途」兜底）。
     */
    fun matchBidirectional(
        tags: List<Tag>,
        text: String,
        preferredTagName: String = "",
        learnedKeywords: Map<String, Set<String>> = emptyMap()
    ): Tag? {
        if (tags.isEmpty()) return null
        val haystack = normalize(text)
        val preferred = normalize(preferredTagName)

        var best: Tag? = null
        var bestScore = 0
        for (tag in tags) {
            val name = normalize(tag.name)
            if (name.isEmpty()) continue
            var score = 0

            // 反向最高优先：用户本次标注明确选的用途，同页面照用。
            if (preferred.isNotEmpty() && name == preferred) score += PREFERRED_EXACT_SCORE
            else if (preferred.isNotEmpty() && (name.contains(preferred) || preferred.contains(name))) {
                score += PREFERRED_PARTIAL_SCORE
            }

            // 正向：标签名出现在原文里；长名更具体，权重随长度增长。
            if (haystack.isNotEmpty() && tag.name.trim().length >= 2 && haystack.contains(name)) {
                score += FORWARD_BASE_SCORE + name.length * FORWARD_LEN_WEIGHT
            }

            // 反向：该标签被用户标注过的关键词再扫原文；每个命中的词加权，封顶防止长文本刷分。
            val words = learnedKeywords[name].orEmpty()
            if (haystack.isNotEmpty() && words.isNotEmpty()) {
                val hits = words.count { it.length >= 2 && haystack.contains(it) }
                score += (hits * REVERSE_WORD_WEIGHT).coerceAtMost(REVERSE_SCORE_CAP)
            }

            if (score > bestScore || (score == bestScore && score > 0 && name.length > normalize(best?.name.orEmpty()).length)) {
                bestScore = score
                best = tag
            }
        }
        return best.takeIf { bestScore > 0 }
    }

    /**
     * 从一条用户标注的「用途文字行」里提取可作为反向关键词的 token。
     * 去掉金额数字、货币符号、日期和常见 UI 噪声词，只留 2~12 字的中英文片段。
     * 用显式空白替换而不是 `\\s` 字符类（Android 17 ICU 解析差异）。
     */
    fun keywordsFromLine(line: String): List<String> {
        if (line.isBlank()) return emptyList()
        var s = line.trim().lowercase()
        for (ch in charArrayOf('¥', '￥', '−', '－', '−', ',', '，', '。', '：', ':', '；', ';', '/', '\\', '(', ')', '（', '）', '[', ']', '【', '】', '"', '\'', '·', '•', '-', '+')) {
            s = s.replace(ch.toString(), " ")
        }
        s = s.replace("\t", " ").replace("\n", " ").replace("\r", " ").replace("\u00A0", " ")
        return s.split(' ')
            .map { it.trim() }
            .filter { it.length in 2..12 }
            .filter { it.any { c -> c.isLetter() } } // 纯数字（单号 / 金额）不当关键词
            .filter { it !in UI_NOISE_WORDS }
            .distinct()
    }

    /** 用途标签名是否命中某个分类名；用于把标签直接映射到用户自己的分类。 */
    fun categoryIdByName(tagName: String, categories: List<Pair<Long, String>>): Long? {
        val name = normalize(tagName)
        if (name.isEmpty()) return null
        return categories.firstOrNull { normalize(it.second).contains(name) || name.contains(normalize(it.second)) }
            ?.first
    }

    private const val PREFERRED_EXACT_SCORE = 1000
    private const val PREFERRED_PARTIAL_SCORE = 500
    private const val FORWARD_BASE_SCORE = 10
    private const val FORWARD_LEN_WEIGHT = 2
    private const val REVERSE_WORD_WEIGHT = 20
    private const val REVERSE_SCORE_CAP = 120

    private val UI_NOISE_WORDS = setOf(
        "支付", "付款", "收款", "成功", "完成", "详情", "订单", "交易", "账单",
        "微信", "支付宝", "银行卡", "零钱", "余额", "金额", "商户", "备注", "用途", "时间",
        // 常见完成态短语：整体是 UI 提示，不是用途词，必须整条滤掉（单靠「支付」切不干净）。
        "支付成功", "付款成功", "收款成功", "交易成功", "转账成功", "支付完成"
    )
}
