package com.azu.bookkeeper.automation.classify

/**
 * v1.5.6：用途「反向词库」的进程内学习层（不落库，用户拍板位置/词库都只做运行时辅助）。
 *
 * 用户标注页选了用途分类、并指认了「哪一行是这个用途」时，把这行的关键词记到该分类名下：
 * 下次同账本再识别，即使账单页只写了商品名、没写分类名，[PurposeTagResolver.matchBidirectional]
 * 也能靠这些词反向命中，不再只依赖界面上的分类按钮。
 *
 * 与 [AnnotationPositionTracker] 同口径：进程内 LRU、有界、可随时 clear；
 * 词库丢了只影响「反向加速」，落库的 purpose_tag_id/purpose_line 标注仍在，识别行为不退化。
 */
object PurposeKeywordStore {

    private const val MAX_TAGS = 200
    private const val MAX_WORDS_PER_TAG = 30

    private val store = object : LinkedHashMap<String, MutableSet<String>>(MAX_TAGS, 1f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableSet<String>>?): Boolean =
            size > MAX_TAGS
    }

    /**
     * 学习一条标注：把 [line]（用途文字行）里的关键词并入 [tagName] 名下。
     * @return 是否真的新增了词（供上层判断是否需要记日志）。
     */
    @Synchronized
    fun learn(tagName: String, line: String): Boolean {
        val key = PurposeTagResolver.normalize(tagName)
        if (key.isEmpty() || line.isBlank()) return false
        val words = PurposeTagResolver.keywordsFromLine(line)
        if (words.isEmpty()) return false
        val bucket = store[key] ?: mutableSetOf<String>().also { store[key] = it }
        val before = bucket.size
        bucket.addAll(words.take(MAX_WORDS_PER_TAG))
        return bucket.size > before
    }

    /** 给双向匹配器喂词；返回快照，避免调用方拿到可写引用。 */
    @Synchronized
    fun allKeywords(): Map<String, Set<String>> = store.mapValues { it.value.toSet() }

    @Synchronized
    fun keywordsFor(tagName: String): Set<String> =
        store[PurposeTagResolver.normalize(tagName)]?.toSet() ?: emptySet()

    /** 测试 / 重置用。 */
    @Synchronized
    fun clear() = store.clear()
}
