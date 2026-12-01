package com.azu.bookkeeper.ui.home

import com.azu.bookkeeper.domain.model.Bill

/**
 * 首页分页窗口（v1.3.39）。
 *
 * [bills] 由 SQL `LIMIT limit + 1` 取回：多取的一条只用来判断「还有没有更多」，
 * 不进入 UI。这样首页既不需要知道账本总条数（COUNT 全表），也不需要把历史读进内存。
 */
internal data class PageWindow(
    val bills: List<Bill>,
    val hasMore: Boolean
)

internal fun pageWindow(rows: List<Bill>, limit: Int): PageWindow {
    if (limit <= 0) return PageWindow(emptyList(), false)
    val hasMore = rows.size > limit
    return PageWindow(
        bills = if (hasMore) rows.take(limit) else rows,
        hasMore = hasMore
    )
}
