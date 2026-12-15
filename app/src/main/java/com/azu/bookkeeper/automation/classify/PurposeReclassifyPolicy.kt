package com.azu.bookkeeper.automation.classify

/**
 * v1.5.5：其他支出界面「自动分类」的纯函数策略（无 Android / Room 依赖，可 JVM 单测）。
 *
 * 识别优先级（越靠前越贴近用户自己的口径）：
 * 1. 页面标注：识屏页面此前被用户标注过的用途（分类），整页复用；
 * 2. 历史同类：备注里的商户前缀在账本里已经被归到某个分类，沿用出现次数最多的那个；
 * 3. 关键词规则：category_rules 里启用的关键词命中；
 * 4. 分类名称：备注 / 原文里直接出现某个现有分类名。
 *
 * 只返回「非当前分类」的现有分类（例如目标为「其他支出」时排除它自己），
 * 不认识的新用途一律返回 null，由界面引导用户新建分类，不猜、不造分类。
 */
object PurposeReclassifyPolicy {

    const val REASON_PAGE = "页面标注"
    const val REASON_HISTORY = "历史同类"
    const val REASON_RULE = "关键词规则"
    const val REASON_NAME = "分类名称"

    data class CategoryRef(val categoryId: Long, val name: String)

    data class HistorySample(val remark: String, val categoryId: Long)

    data class RuleRef(val keyword: String, val categoryId: Long, val priority: Int = 0)

    data class Suggestion(val categoryId: Long, val categoryName: String, val reason: String)

    /** 统一归一化：去首尾空白、转小写、去空白字符；字符类不写 `\\s` 避开 ICU 差异。 */
    fun normalize(text: String): String = text.trim().lowercase()
        .replace(" ", "")
        .replace("\u00A0", "")
        .replace("\t", "")
        .replace("\n", "")
        .replace("\r", "")

    /**
     * 备注约定「商户 · 购买内容」，取商户段作为「历史同类」的键。
     * 没有分隔符时整段备注视为商户（同样归一化后比较）。
     */
    fun merchantKey(remark: String): String {
        val raw = remark.trim()
        if (raw.isEmpty()) return ""
        val sep = raw.indexOf(" · ").takeIf { it >= 0 } ?: raw.indexOf('·')
        val head = if (sep >= 0) raw.substring(0, sep) else raw
        return normalize(head)
    }

    /**
     * 从账本历史账单里统计「商户键 → 分类」：只统计有效分类，出现次数最多者胜出；
     * 次数相同时取分类 id 较小的，保证结果稳定（同输入同输出，便于单测）。
     */
    fun buildHistory(samples: List<HistorySample>, validCategoryIds: Set<Long>): Map<String, Long> {
        val counts = LinkedHashMap<String, MutableMap<Long, Int>>()
        samples.forEach { sample ->
            if (sample.categoryId <= 0L || sample.categoryId !in validCategoryIds) return@forEach
            val key = merchantKey(sample.remark)
            if (key.isEmpty()) return@forEach
            val bucket = counts.getOrPut(key) { LinkedHashMap() }
            bucket[sample.categoryId] = (bucket[sample.categoryId] ?: 0) + 1
        }
        return counts.mapValues { (_, bucket) ->
            bucket.entries
                .sortedWith(compareByDescending<Map.Entry<Long, Int>> { it.value }.thenBy { it.key })
                .first().key
        }
    }

    fun suggest(
        remark: String,
        rawText: String,
        pageCategory: CategoryRef?,
        history: Map<String, Long>,
        categories: List<CategoryRef>,
        rules: List<RuleRef>,
        excludedCategoryIds: Set<Long>
    ): Suggestion? {
        val available = categories
            .filter { it.categoryId > 0L && it.categoryId !in excludedCategoryIds }
            .associateBy { it.categoryId }
        if (available.isEmpty()) return null

        // 1) 页面标注（用户明确教过这一页）
        pageCategory?.let { ref ->
            available[ref.categoryId]?.let {
                return Suggestion(it.categoryId, it.name, REASON_PAGE)
            }
        }

        val text = normalize(remark + "\n" + rawText)
        if (text.isEmpty()) return null

        // 2) 历史同类：先精确商户键，再退化为「历史商户键包含于文本」
        val key = merchantKey(remark)
        if (key.isNotEmpty()) {
            history[key]?.let { id ->
                available[id]?.let { return Suggestion(it.categoryId, it.name, REASON_HISTORY) }
            }
        }
        history.entries
            .filter { it.key.length >= 2 && text.contains(it.key) }
            .sortedByDescending { it.key.length }
            .forEach { entry ->
                available[entry.value]?.let { return Suggestion(it.categoryId, it.name, REASON_HISTORY) }
            }

        // 3) 关键词规则（priority 高优先，同级取更长的关键词避免短词误配）
        rules
            .filter { it.keyword.isNotBlank() && it.categoryId in available }
            .sortedWith(
                compareByDescending<RuleRef> { it.priority }.thenByDescending { it.keyword.trim().length }
            )
            .firstOrNull { rule ->
                val kw = normalize(rule.keyword)
                kw.isNotEmpty() && text.contains(kw)
            }
            ?.let { rule ->
                available[rule.categoryId]?.let { return Suggestion(it.categoryId, it.name, REASON_RULE) }
            }

        // 4) 分类名称直接出现在文本里（单字分类不参与，避免满屏误配）
        categories
            .filter { it.categoryId in available && it.name.trim().length >= 2 }
            .filter { text.contains(normalize(it.name)) }
            .maxByOrNull { it.name.trim().length }
            ?.let { return Suggestion(it.categoryId, it.name, REASON_NAME) }

        return null
    }
}
