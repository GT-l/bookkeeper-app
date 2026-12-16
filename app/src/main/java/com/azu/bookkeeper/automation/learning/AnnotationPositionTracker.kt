package com.azu.bookkeeper.automation.learning

/**
 * v1.5.6：标注「位置」的进程内辅助学习层。
 *
 * 用户拍板：位置不写数据库，也不写导出配置；它只是辅助识别算法的运行时信号——
 * 记住「同一类页面上，第 N 行的文字通常是什么字段」，下次识别时给抽取器一个位置先验。
 * 真正的识别依据仍是落库的 amount_line / purpose_line（见 PageTextAnnotationUseCase），
 * 所以进程重启、缓存清空都不会改变已有的标注行为，只会丢失「位置加速」这一层。
 *
 * 为什么用进程内 LRU 而不是永久 Map：位置先验只是加速信号，页面改版后旧位置会失效；
 * 无限增长会吃内存，512 页上限 + accessOrder 淘汰最近最少用的页，兼顾命中率与有界性。
 * 所有公开方法都在 object 上加 @Synchronized——识屏线程与标注 UI 线程会并发读写。
 */
object AnnotationPositionTracker {

    const val ROLE_AMOUNT = "AMOUNT"
    const val ROLE_PURPOSE = "PURPOSE"
    const val ROLE_REMARK = "REMARK"
    const val ROLE_GOODS = "GOODS"

    /** 一页的统计：行号 → 各字段被标注的次数。 */
    data class PageHints(val byIndex: Map<Int, Map<String, Int>>)

    private const val MAX_PAGES = 512
    private val pages = object : LinkedHashMap<String, PageHints>(MAX_PAGES, 1f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PageHints>?): Boolean =
            size > MAX_PAGES
    }

    /**
     * 学习一页的位置标注。
     * @param lines 识别结果逐行文本（与标注页展示顺序一致）。
     * @param assignments 行号 → 字段角色；行号越界或角色非法时忽略，不抛异常。
     */
    @Synchronized
    fun learn(pageHash: String, lines: List<String>, assignments: Map<Int, String>) {
        if (pageHash.isBlank() || lines.isEmpty() || assignments.isEmpty()) return
        val current = pages[pageHash]?.byIndex?.toMutableMap() ?: mutableMapOf()
        assignments.forEach { (index, role) ->
            if (index !in lines.indices || role !in VALID_ROLES) return@forEach
            val counts = current[index]?.toMutableMap() ?: mutableMapOf()
            counts[role] = (counts[role] ?: 0) + 1
            current[index] = counts
        }
        pages[pageHash] = PageHints(current)
    }

    /** 某页的位置统计；未学习过返回 null。 */
    @Synchronized
    fun hints(pageHash: String): PageHints? = pages[pageHash]

    /** 某行历史上最常被标成的字段；并列时按 AMOUNT > PURPOSE > GOODS > REMARK 固定顺序，保证确定性。 */
    @Synchronized
    fun bestRole(pageHash: String, index: Int): String? {
        val counts = pages[pageHash]?.byIndex?.get(index) ?: return null
        // maxByOrNull 遇并列返回首个；按 ROLE_ORDER 排序后取，保证优先级确定。
        return ROLE_ORDER.filter { it in counts }.maxByOrNull { counts[it]!! }
    }

    /** 找某页历史上被标成 [role] 的第一个行号；没有返回 null。 */
    @Synchronized
    fun firstIndexOf(pageHash: String, role: String): Int? =
        pages[pageHash]?.byIndex?.filter { role in it.value }?.keys?.minOrNull()

    /** 全部字段都被识别成同一行时也要有确定结果——测试用，生产不调用。 */
    @Synchronized
    fun clear() = pages.clear()

    private val VALID_ROLES = setOf(ROLE_AMOUNT, ROLE_PURPOSE, ROLE_REMARK, ROLE_GOODS)
    private val ROLE_ORDER = listOf(ROLE_AMOUNT, ROLE_PURPOSE, ROLE_GOODS, ROLE_REMARK)
}
